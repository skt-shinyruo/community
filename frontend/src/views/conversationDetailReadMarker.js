import { markImConversationRead } from '../api/services/imCoreChatService'
import { useInboxUnreadStore } from '../stores/inboxUnread'
import { advanceConversationSeqWaterline } from './conversationDetailState'

/**
 * 私信已读上报的连续 seq 水位：只在已知消息连续覆盖时推进。
 * 帧乱序（先到大 seq、中间缺失）不把未收到的消息提前标读；缺口被后续帧补齐后一次性推进。
 *
 * 每个会话单独维护上报队列：同会话同时只有一笔 HTTP 在途，期间的新水位合并为最大 seq
 * （latest-wins、不回退）；reset 只清当前水位，不丢弃上一会话已在途/待发的上报。
 */
export function createConversationReadMarker() {
  let waterline = 0
  /** @type {Map<string, { highestSeq: number, pendingSeq: number, inflightSeq: number, running: { promise: Promise<void> } | null }>} */
  const conversationStates = new Map()

  function conversationState(conversationId) {
    const key = String(conversationId || '')
    let state = conversationStates.get(key)
    if (!state) {
      state = { highestSeq: 0, pendingSeq: 0, inflightSeq: 0, running: null }
      conversationStates.set(key, state)
    }
    return state
  }

  /** @param {{ promise: Promise<void> }} run */
  async function drainReports(conversationId, state, run) {
    try {
      while (state.pendingSeq > 0) {
        const targetSeq = state.pendingSeq
        state.pendingSeq = 0
        state.inflightSeq = targetSeq
        try {
          await markImConversationRead(conversationId, targetSeq)
          useInboxUnreadStore().scheduleRefresh()
        } catch {
          // 已读上报失败静默，不阻塞会话流程；后续推进/重连再次上报。
        }
      }
    } finally {
      state.inflightSeq = 0
      if (state.running === run) state.running = null
    }
  }

  /** 已读落库后调度壳层未读角标刷新（防抖合并高频帧）；已读与角标失败都静默，不影响会话流程。 */
  function report(conversationId, lastReadSeq) {
    const key = String(conversationId || '')
    const seq = Number(lastReadSeq)
    if (!key || !Number.isSafeInteger(seq) || seq <= 0) return Promise.resolve()
    const state = conversationState(key)
    // 同会话迟到/回退的水位不覆盖已排队或已发出的更高水位。
    if (seq < state.highestSeq) return state.running?.promise || Promise.resolve()
    state.highestSeq = seq
    if (state.running) {
      if (seq > Math.max(state.inflightSeq, state.pendingSeq)) state.pendingSeq = seq
      return state.running.promise
    }
    state.pendingSeq = seq
    /** @type {{ promise: Promise<void> }} */
    const run = { promise: Promise.resolve() }
    state.running = run
    run.promise = drainReports(key, state, run)
    return run.promise
  }

  function reset() {
    waterline = 0
  }

  /**
   * 以 HTTP 历史页确认的连续水位为锚重定基线并上报当前水位：
   * 加载期间乱序到达的实时帧只在连续覆盖时推进，缺口之后的消息不提前标读。
   */
  async function anchorAndReport(conversationId, confirmedWaterline, items) {
    if (Number.isSafeInteger(confirmedWaterline) && confirmedWaterline > waterline) {
      waterline = advanceConversationSeqWaterline(confirmedWaterline, items)
    }
    if (waterline > 0) await report(conversationId, waterline)
  }

  /** 实时帧合并后连续推进水位；只有推进才上报。 */
  async function advanceAndReport(conversationId, items) {
    const next = advanceConversationSeqWaterline(waterline, items)
    if (next <= waterline) return
    waterline = next
    await report(conversationId, next)
  }

  return { reset, anchorAndReport, advanceAndReport }
}
