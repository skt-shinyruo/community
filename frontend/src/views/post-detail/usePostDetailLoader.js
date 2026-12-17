// @ts-check
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '../../stores/auth'
import { identityScope } from '../../stores/identityScope'
import { useSocialPrefsStore } from '../../stores/socialPrefs'
import { useTaxonomyStore } from '../../stores/taxonomy'
import { createLatestRequestTracker } from '../../utils/latestRequest'
import { markPostRead } from '../../utils/readTracker'
import { normalizeOpaqueId, sameOpaqueId } from '../../utils/opaqueId'
import { getUserProfile } from '../../api/services/userService'
import { getPostDetail } from '../../api/services/postService'
import { usePostDetailActions } from './usePostDetailActions'
import { usePostDetailDiscussion } from './usePostDetailDiscussion'

export function usePostDetailLoader() {
  const route = useRoute()
  const router = useRouter()
  const auth = useAuthStore()
  const prefs = useSocialPrefsStore()
  const taxonomy = useTaxonomyStore()

  const authed = computed(() => !!auth.accessToken)
  const postId = computed(() => normalizeOpaqueId(route.params.postId))
  const meUserId = computed(() => normalizeOpaqueId(auth.userId))
  const post = ref(/** @type {Record<string, any> | null} */ (null))
  const postAuthor = ref(/** @type {Record<string, any> | null} */ (null))
  const loading = ref(false)
  const error = ref('')
  const postRequestTracker = createLatestRequestTracker()

  function categoryLabel(id) {
    const categoryId = normalizeOpaqueId(id)
    if (!categoryId) return ''
    return taxonomy.categoriesById.get(categoryId)?.name || `分类#${categoryId}`
  }

  function captureViewScope() {
    return {
      authScope: identityScope(auth),
      postId: normalizeOpaqueId(postId.value)
    }
  }

  function isCurrentViewScope(scope) {
    return scope?.authScope === identityScope(auth)
      && sameOpaqueId(scope?.postId, postId.value)
  }

  let actions
  async function loadPost() {
    const token = postRequestTracker.begin()
    error.value = ''
    loading.value = true
    try {
      const resp = await getPostDetail(postId.value)
      if (!postRequestTracker.isCurrent(token)) return
      post.value = resp?.data || null
      actions.applyPostLikeOverlay()
      // 主帖详情就绪即结束主骨架；作者资料与关注状态并行补齐，不阻塞首屏。
      loading.value = false

      const userId = post.value?.userId
      if (!userId) postAuthor.value = null
      const profileTask = userId
        ? getUserProfile(userId)
          .catch(() => null)
          .then((author) => {
            if (!postRequestTracker.isCurrent(token)) return
            postAuthor.value = author
          })
        : Promise.resolve()
      const followTask = actions.loadFollowStatus()
      await Promise.all([profileTask, followTask])
    } catch (cause) {
      if (postRequestTracker.isCurrent(token)) error.value = cause?.message || '加载失败'
    } finally {
      if (postRequestTracker.isCurrent(token)) loading.value = false
    }
  }

  const discussion = usePostDetailDiscussion({
    authed,
    postId,
    meUserId,
    post,
    captureViewScope,
    isCurrentViewScope
  })

  async function reload() {
    const scope = captureViewScope()
    if (authed.value) {
      try {
        await prefs.ensureBlocked()
      } catch {
        // The blocked-user list is optional context and must not prevent reading the post.
      }
    } else {
      prefs.clear()
    }
    if (!isCurrentViewScope(scope)) return
    // 主帖与评论相互独立：拉黑上下文就绪后并发读取，失效响应由各自 tracker/scope 丢弃。
    await Promise.all([loadPost(), discussion.load()])
  }

  actions = usePostDetailActions({
    auth,
    authed,
    postId,
    post,
    meUserId,
    error,
    captureViewScope,
    isCurrentViewScope,
    refreshPost: loadPost,
    applyCommentEdit: discussion.model.applyCommentEdit,
    reloadPage: reload
  })

  function goLogin() {
    router.push({ name: 'login', query: { redirect: route.fullPath || `/posts/${postId.value || ''}` } })
  }

  const page = reactive({
    authed,
    postId,
    post,
    postAuthor,
    loading,
    error,
    categoryLabel,
    reload,
    goLogin
  })

  watch(
    () => identityScope(auth),
    () => {
      postRequestTracker.invalidate()
      discussion.resetForIdentity()
      actions.resetForIdentity()
      reload()
    }
  )

  watch(
    () => route.params.postId,
    () => {
      postRequestTracker.invalidate()
      post.value = null
      postAuthor.value = null
      discussion.resetForPost()
      actions.resetForPost()
      if (authed.value && meUserId.value) markPostRead(postId.value, { identityId: meUserId.value })
      reload()
    }
  )

  onBeforeUnmount(() => {
    postRequestTracker.invalidate()
    discussion.dispose()
    actions.dispose()
  })

  onMounted(() => {
    taxonomy.ensureCategories()
    discussion.restoreDraft()
    if (authed.value && meUserId.value) markPostRead(postId.value, { identityId: meUserId.value })
    reload()
  })

  return {
    page,
    postActions: actions.model,
    discussion: discussion.model
  }
}
