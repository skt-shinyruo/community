import { computed, nextTick, reactive, ref, unref, watch } from 'vue'
import { listImConversationHistory } from '../api/services/imCoreChatService'
import { imRealtimeClient } from '../im/imRealtimeClient'
import { useAuthStore } from '../stores/auth'
import { identityScope } from '../stores/identityScope'
import { showToast } from '../ui/toastService'
import { createLatestRequestTracker } from '../utils/latestRequest'
import { normalizeOpaqueId, sameOpaqueId } from '../utils/opaqueId'
import {
  advanceConversationSeqWaterline,
  commitPendingConversationMessage,
  confirmOwnPendingConversationEcho,
  createPendingConversationMessage,
  failPendingConversationMessage,
  findLatestConversationSeq,
  findOwnPendingEchoMatch,
  mapConversationMessage,
  mergeConversationMessages,
  parseConversationTargetId,
  retryFailedConversationMessage
} from './conversationDetailState'
import {
  createConversationHistoryBackfill,
  createHistoryFlowState,
  resetHistoryFlowState
} from './conversationDetailHistoryFlow'
import { createPendingSendTimers } from './conversationDetailPendingSends'
import { createConversationReadMarker } from './conversationDetailReadMarker'

/** @typedef {Record<string, any>} ConversationMessage */
/** @typedef {number | { token: number, scope: unknown }} RequestToken */
/** @typedef {{ scope: string, conversationId: string, meId: string, targetId: string }} ConversationViewContext */
/** @typedef {{ token: RequestToken, context: ConversationViewContext, messages: ConversationMessage[] }} LatestLoadBuffer */

/**
 * @param {{ conversationId: import('vue').MaybeRef<unknown>, chatArea: import('vue').Ref<HTMLElement | null> }} options
 */
export function useConversationDetailWorkflow({ conversationId: conversationIdSource, chatArea }) {
  const auth = useAuthStore()
  const loading = ref(false)
  const loadingHistory = ref(false)
  const items = ref(/** @type {ConversationMessage[]} */ ([]))
  const nextBeforeSeq = ref(/** @type {number | null} */ (null))
  const hasMoreHistory = ref(false)
  const error = ref('')
  const content = ref('')
  const sending = ref(false)
  const realtimeState = ref({ ...imRealtimeClient.state })
  const pendingClientMsgIds = new Set(/** @type {string[]} */ ([]))
  const pendingSendTimers = createPendingSendTimers({ onTimeout: failLostPendingSend })
  const readMarker = createConversationReadMarker()
  const loadRequestTracker = createLatestRequestTracker()
  const unsubscribers = /** @type {Array<() => void>} */ ([])
  /** @type {(() => void) | null} */
  let stopScopeWatch = null
  /** @type {LatestLoadBuffer | null} */
  let latestLoadBuffer = null
  let mounted = false

  const conversationId = computed(() => String(unref(conversationIdSource) || '').trim())
  // meId 取轮换期间也稳定的已解析身份：401 静默刷新的 me=null 窗口内
  // 实时消息匹配、发送与已读回执不被打断。
  const meId = computed(() => normalizeOpaqueId(auth.identityUserId))
  const targetId = computed(() => parseConversationTargetId(conversationId.value, meId.value))
  const realtimeReady = computed(() => realtimeState.value.authed === true)
  const realtimeStatusText = computed(() => {
    if (realtimeState.value.authed) return '实时已就绪'
    if (realtimeState.value.connected) return '实时认证中'
    return '实时未连接'
  })
  const messages = computed(() => items.value.map(({
    messageIdentity: _messageIdentity,
    requestId: _requestId,
    ...message
  }) => ({
    ...message,
    timeLabel: new Date(message.createTime).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
  })))
  const canSend = computed(() => auth.authed && Boolean(targetId.value))
  const historyFlow = createHistoryFlowState()

  function currentViewScope() {
    return `${identityScope(auth)}:${conversationId.value}`
  }

  function captureViewContext() {
    return {
      scope: currentViewScope(),
      conversationId: conversationId.value,
      meId: meId.value,
      targetId: targetId.value
    }
  }

  function resetHistoryFlow() {
    resetHistoryFlowState(historyFlow, currentViewScope())
  }

  /**
   * @param {RequestToken} token
   * @param {ConversationViewContext} context
   */
  function isCurrentRequest(token, context) {
    return loadRequestTracker.isCurrent(token) && currentViewScope() === context.scope
  }

  function scrollToBottom(viewScope = currentViewScope()) {
    nextTick(() => {
      if (currentViewScope() === viewScope && chatArea.value) {
        chatArea.value.scrollTop = chatArea.value.scrollHeight
      }
    })
  }

  function refresh() {
    const context = captureViewContext()
    const running = loadLatestHistory(context)
    const canEstablishBaseline = auth.authed && context.conversationId && context.meId && context.targetId
    if (historyFlow.waterline == null && canEstablishBaseline) {
      const baselineRun = {
        generation: historyFlow.generation,
        scope: context.scope,
        round: historyFlow.baseline.round + 1,
        promise: running
      }
      historyFlow.baseline.round = baselineRun.round
      historyFlow.baseline.run = baselineRun
      historyFlow.phase = 'loading-baseline'
      void running.finally(() => {
        if (historyFlow.baseline.run !== baselineRun) return
        historyFlow.baseline.run = null
        if (historyFlow.activeRun == null) historyFlow.phase = 'idle'
      })
    }
    return running
  }

  /** @param {ConversationViewContext} context */
  async function loadLatestHistory(context) {
    const token = loadRequestTracker.begin()
    if (!auth.authed || !context.conversationId || !context.meId || !context.targetId) {
      loading.value = false
      return
    }
    const bufferedMessages = /** @type {ConversationMessage[]} */ ([])
    latestLoadBuffer = { token, context, messages: bufferedMessages }
    error.value = ''
    loadingHistory.value = false
    loading.value = true
    try {
      const response = await listImConversationHistory(context.conversationId, { limit: 50 })
      if (!isCurrentRequest(token, context)) return
      const historyMessages = (Array.isArray(response?.items) ? response.items : []).map(mapConversationMessage)
      historyFlow.waterline = historyFlow.waterline == null
        ? findLatestConversationSeq(historyMessages)
        : advanceConversationSeqWaterline(historyFlow.waterline, historyMessages)
      const localDeliveryMessages = items.value.filter((message) =>
        message?.deliveryState === 'pending' || message?.deliveryState === 'failed'
      )
      items.value = mergeConversationMessages([], [
        ...historyMessages,
        ...bufferedMessages,
        ...localDeliveryMessages
      ])
      if (latestLoadBuffer?.token === token) latestLoadBuffer = null
      nextBeforeSeq.value = response?.nextBeforeSeq ?? null
      hasMoreHistory.value = Boolean(response?.hasMore && nextBeforeSeq.value != null)

      // 已读按连续水位上报：HTTP 历史页为锚，乱序实时帧只在连续覆盖时推进。
      // 上报不阻塞历史加载完成与滚动；marker 内部按会话合并 in-flight 请求。
      void readMarker.anchorAndReport(context.conversationId, historyFlow.waterline, items.value)
      if (isCurrentRequest(token, context)) scrollToBottom(context.scope)
    } catch (cause) {
      if (isCurrentRequest(token, context)) error.value = cause?.message || '加载失败'
    } finally {
      if (latestLoadBuffer?.token === token) latestLoadBuffer = null
      if (isCurrentRequest(token, context)) loading.value = false
    }
  }

  async function loadEarlier() {
    if (loading.value || loadingHistory.value || !hasMoreHistory.value || nextBeforeSeq.value == null) return

    const token = loadRequestTracker.begin()
    const context = captureViewContext()
    if (!auth.authed || !context.conversationId || !context.meId || !context.targetId) return
    const previousHeight = chatArea.value?.scrollHeight || 0
    const previousTop = chatArea.value?.scrollTop || 0
    const beforeSeq = nextBeforeSeq.value
    loadingHistory.value = true
    error.value = ''
    try {
      const response = await listImConversationHistory(context.conversationId, { beforeSeq, limit: 50 })
      if (!isCurrentRequest(token, context)) return

      const historyMessages = (Array.isArray(response?.items) ? response.items : []).map(mapConversationMessage)
      items.value = mergeConversationMessages(items.value, historyMessages)
      nextBeforeSeq.value = response?.nextBeforeSeq ?? null
      hasMoreHistory.value = Boolean(response?.hasMore && nextBeforeSeq.value != null)

      await nextTick()
      if (isCurrentRequest(token, context) && chatArea.value) {
        chatArea.value.scrollTop = previousTop + (chatArea.value.scrollHeight - previousHeight)
      }
    } catch (cause) {
      if (isCurrentRequest(token, context)) error.value = cause?.message || '加载更早消息失败'
    } finally {
      if (isCurrentRequest(token, context)) loadingHistory.value = false
    }
  }

  /**
   * 失联兜底：超时仍未收到回执的 pending 发送转为失败态。
   * committed / reject 回执与重连 backfill 都会先把 clientMsgId 移出 pending 集合，
   * 正常路径的发送不会被迟到的超时器误伤。
   * @param {string} clientMsgId
   */
  function failLostPendingSend(clientMsgId) {
    if (!pendingClientMsgIds.has(clientMsgId)) return
    pendingClientMsgIds.delete(clientMsgId)
    const isLostPending = (/** @type {ConversationMessage} */ item) =>
      item.clientMsgId === clientMsgId && item.deliveryState === 'pending' && sameOpaqueId(item.fromId, meId.value)
    if (!items.value.some(isLostPending)) return
    items.value = items.value.map((item) =>
      isLostPending(item) ? failPendingConversationMessage(item) : item
    )
    error.value = '发送超时，请检查网络后重试'
    try {
      showToast({ type: 'error', title: '发送失败', text: '发送超时，请检查网络后重试' })
    } catch {}
  }

  async function send() {
    if (!content.value.trim() || !targetId.value) return

    sending.value = true
    try {
      if (!realtimeState.value.connected) throw new Error('IM 未连接')
      if (!realtimeState.value.authed) throw new Error('IM 正在认证，请稍后重试')
      const pendingContent = content.value
      const clientMsgId = imRealtimeClient.sendPrivateText({
        toUserId: targetId.value,
        content: pendingContent
      })
      if (clientMsgId) {
        pendingClientMsgIds.add(String(clientMsgId))
        pendingSendTimers.arm(String(clientMsgId))
        items.value = mergeConversationMessages(items.value, [createPendingConversationMessage({
          clientMsgId,
          fromId: meId.value,
          toId: targetId.value,
          content: pendingContent
        })])
        scrollToBottom()
      }
      content.value = ''
      error.value = ''
    } catch (cause) {
      error.value = cause?.message || '发送失败'
    } finally {
      sending.value = false
    }
  }

  /**
   * 重试失败消息是同一个写尝试：复用原 clientMsgId 作为幂等键，不生成新 key，
   * 服务端按发送者作用域的 clientMsgId 去重，已落库的尝试不会因重试产生重复消息。
   * @param {unknown} clientMsgId
   */
  function retrySend(clientMsgId) {
    const id = String(clientMsgId || '').trim()
    if (!id) return
    const failed = items.value.find((item) =>
      item.clientMsgId === id && item.deliveryState === 'failed' && sameOpaqueId(item.fromId, meId.value)
    )
    if (!failed) return
    try {
      if (!realtimeState.value.connected) throw new Error('IM 未连接')
      if (!realtimeState.value.authed) throw new Error('IM 正在认证，请稍后重试')
      imRealtimeClient.sendPrivateText({
        toUserId: failed.toId,
        content: failed.content,
        clientMsgId: id
      })
      pendingClientMsgIds.add(id)
      pendingSendTimers.arm(id)
      items.value = items.value.map((item) =>
        item.clientMsgId === id && sameOpaqueId(item.fromId, meId.value)
          ? retryFailedConversationMessage(item)
          : item
      )
      error.value = ''
      scrollToBottom()
    } catch (cause) {
      error.value = cause?.message || '发送失败'
    }
  }

  function resetForViewScope() {
    loadRequestTracker.invalidate()
    resetHistoryFlow()
    latestLoadBuffer = null
    loading.value = false
    loadingHistory.value = false
    items.value = []
    nextBeforeSeq.value = null
    hasMoreHistory.value = false
    error.value = ''
    content.value = ''
    sending.value = false
    readMarker.reset()
    pendingClientMsgIds.clear()
    pendingSendTimers.disarmAll()
    if (auth.authed && conversationId.value && meId.value && targetId.value) refresh()
  }

  /** @param {ConversationViewContext} context */
  function canLoadConversation(context) {
    return auth.authed && Boolean(context.conversationId && context.meId && context.targetId)
  }

  const { backfillAfterReconnect } = createConversationHistoryBackfill({
    historyFlow,
    items,
    error,
    pendingClientMsgIds,
    currentViewScope,
    captureViewContext,
    canLoadConversation,
    refresh,
    isCurrentRequest,
    getLatestLoadBuffer: () => latestLoadBuffer,
    scrollToBottom
  })

  async function handlePrivateMessage(frame) {
    const context = captureViewContext()
    if (!auth.authed || !context.targetId || !frame || frame.conversationId !== context.conversationId) return
    // 入站帧已在 realtime client 内完成校验与归一（含 createdAtEpochMs 时间戳字段），
    // 这里与 HTTP history 共用同一份消息映射。
    const message = mapConversationMessage(frame)
    const belongsToCurrentParticipants =
      (sameOpaqueId(message.fromId, context.meId) && sameOpaqueId(message.toId, context.targetId)) ||
      (sameOpaqueId(message.fromId, context.targetId) && sameOpaqueId(message.toId, context.meId))
    if (!belongsToCurrentParticipants || currentViewScope() !== context.scope) return

    // 自己消息的服务端回声（不携带 clientMsgId）与 committed 回执可能乱序：
    // 认领仍在途的 pending 气泡并直接确认，避免回声先到时出现短暂的重复气泡。
    let incoming = message
    const pendingEcho = findOwnPendingEchoMatch(items.value, message)
    const echoClientMsgId = pendingEcho ? String(pendingEcho.clientMsgId || '') : ''
    if (pendingEcho && pendingClientMsgIds.has(echoClientMsgId)) {
      incoming = confirmOwnPendingConversationEcho(pendingEcho, incoming)
      pendingClientMsgIds.delete(echoClientMsgId)
      pendingSendTimers.disarm(echoClientMsgId)
    }

    if (latestLoadBuffer && isCurrentRequest(latestLoadBuffer.token, latestLoadBuffer.context)) {
      latestLoadBuffer.messages.push(incoming)
    }
    const previousMaxSeq = findLatestConversationSeq(items.value)
    const previousLength = items.value.length
    const mergedItems = mergeConversationMessages(items.value, [incoming])
    items.value = mergedItems
    const nextMaxSeq = findLatestConversationSeq(mergedItems)
    const isNewTail = mergedItems.length > previousLength && nextMaxSeq > previousMaxSeq
    if (isNewTail) scrollToBottom(context.scope)

    // 已读按连续水位上报：乱序帧不提前标读缺口之后的消息，且不阻塞实时帧处理。
    if (sameOpaqueId(message.toId, context.meId)) {
      void readMarker.advanceAndReport(context.conversationId, mergedItems)
    }
  }

  function handleSendCommitted(message) {
    if (String(message?.cmd || '') !== 'sendPrivateText') return
    const clientMsgId = String(message?.clientMsgId || '')
    if (!clientMsgId || !pendingClientMsgIds.has(clientMsgId)) return
    const pending = items.value.find((item) =>
      item.clientMsgId === clientMsgId && sameOpaqueId(item.fromId, meId.value)
    )
    if (!pending) return
    // committed 事件由 realtime client 归一（seq / messageId 已校验），这里必然能落账；
    // 收不到回执的 pending 仍由超时兜底与重连 backfill 以 HTTP 事实收敛。
    items.value = mergeConversationMessages(items.value, [commitPendingConversationMessage(pending, message)])
    pendingSendTimers.disarm(clientMsgId)
    pendingClientMsgIds.delete(clientMsgId)
  }

  function handleSendFailed(message) {
    if (String(message?.cmd || '') !== 'sendPrivateText') return
    const clientMsgId = String(message?.clientMsgId || '')
    if (!clientMsgId || !pendingClientMsgIds.has(clientMsgId)) return
    pendingSendTimers.disarm(clientMsgId)
    pendingClientMsgIds.delete(clientMsgId)
    items.value = items.value.map((item) =>
      item.clientMsgId === clientMsgId && sameOpaqueId(item.fromId, meId.value)
        ? failPendingConversationMessage(item)
        : item
    )

    const failureMessage = String(message?.message || '发送失败')
    error.value = failureMessage
    try {
      const traceId = String(message?.traceId || '')
      const traceSuffix = traceId ? ` (traceId=${traceId})` : ''
      showToast({ type: 'error', title: '发送失败', text: `${failureMessage}${traceSuffix}` })
    } catch {}
  }

  function subscribe(event, handler) {
    unsubscribers.push(imRealtimeClient.on(event, handler))
  }

  function mount() {
    if (mounted) return
    mounted = true
    resetHistoryFlow()
    realtimeState.value = { ...imRealtimeClient.state }
    stopScopeWatch = watch(currentViewScope, resetForViewScope)
    subscribe('privateMessage', handlePrivateMessage)
    subscribe('stateChanged', (state) => {
      const wasAuthed = realtimeState.value.authed === true
      realtimeState.value = { ...state }
      if (!wasAuthed && realtimeState.value.authed) void backfillAfterReconnect()
    })
    subscribe('sendCommitted', handleSendCommitted)
    subscribe('sendRejected', handleSendFailed)
    if (auth.authed && conversationId.value && meId.value && targetId.value) refresh()
  }

  function unmount() {
    if (!mounted) return
    mounted = false
    stopScopeWatch?.()
    stopScopeWatch = null
    loadRequestTracker.invalidate()
    resetHistoryFlow()
    latestLoadBuffer = null
    pendingClientMsgIds.clear()
    pendingSendTimers.disarmAll()
    for (const unsubscribe of unsubscribers.splice(0)) {
      try { unsubscribe?.() } catch {}
    }
  }

  const model = reactive({
    meId,
    targetId,
    realtimeReady,
    realtimeStatusText,
    loading,
    loadingHistory,
    messages,
    hasMoreHistory,
    error,
    content,
    sending,
    canSend
  })
  const actions = { refresh, loadEarlier, send, retrySend }
  const lifecycle = { mount, unmount }

  return { model, actions, lifecycle }
}
