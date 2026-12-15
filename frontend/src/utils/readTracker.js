import { normalizeOpaqueId } from './opaqueId'
import { safeJsonParse } from './safeJson'

// 本地“已读/未读”追踪（轻量版）。
// 目标：实现类似 Discourse 的 topic 未读提示，但不依赖后端“已读时间线”。

const STORAGE_KEY = 'community.read.posts.v1'
const MAX_ITEMS = 800

/**
 * @typedef {{ lastSeenAt: number, items: Record<string, number> }} PostsReadSnapshot
 */

function storageKey(identityId) {
  const identity = normalizeOpaqueId(identityId)
  return identity ? `${STORAGE_KEY}.${encodeURIComponent(identity)}` : STORAGE_KEY
}

/** @param {unknown} identityId */
export function getPostsReadStorageKey(identityId) {
  return storageKey(identityId)
}

/**
 * 读取某个身份的已读状态快照。列表渲染只应加载一次并按快照派生每张卡片的状态。
 * @param {{ identityId?: unknown }} [options]
 * @returns {PostsReadSnapshot}
 */
export function loadPostsReadSnapshot({ identityId } = {}) {
  return loadState(identityId)
}

/**
 * @param {string} raw
 * @returns {PostsReadSnapshot}
 */
export function parsePostsReadSnapshot(raw) {
  const parsed = safeJsonParse(raw)
  const lastSeenAt = Number(parsed?.lastSeenAt || 0)
  const items = parsed?.items && typeof parsed.items === 'object' ? parsed.items : {}
  return { lastSeenAt: Number.isFinite(lastSeenAt) ? lastSeenAt : 0, items }
}

/** @param {unknown} identityId @returns {PostsReadSnapshot} */
function loadState(identityId) {
  if (typeof window === 'undefined') return { lastSeenAt: 0, items: {} }
  try {
    const raw = window.localStorage.getItem(storageKey(identityId)) || ''
    return parsePostsReadSnapshot(raw)
  } catch {
    return { lastSeenAt: 0, items: {} }
  }
}

/** @param {PostsReadSnapshot} state @param {unknown} identityId */
function saveState(state, identityId) {
  if (typeof window === 'undefined') return
  try {
    window.localStorage.setItem(storageKey(identityId), JSON.stringify(state || {}))
  } catch {
    // ignore
  }
}

/** @param {Record<string, number>} items @returns {Record<string, number>} */
function pruneItems(items) {
  const entries = Object.entries(items || {})
    .map(([k, v]) => /** @type {[string, number]} */ ([String(k), Number(v || 0)]))
    .filter(([, v]) => Number.isFinite(v) && v > 0)
    .sort((a, b) => b[1] - a[1])

  /** @type {Record<string, number>} */
  const pruned = {}
  for (const [k, v] of entries.slice(0, MAX_ITEMS)) {
    pruned[k] = v
  }
  return pruned
}

// 仅获取当前 baseline（不更新 lastSeenAt）。
// - 首次访问返回 now（避免全量显示“未读”）。
/** @param {{ identityId?: unknown, snapshot?: PostsReadSnapshot }} [options] */
export function getPostsListBaselineAt({ identityId, snapshot } = {}) {
  const state = snapshot || loadState(identityId)
  const prev = Number(state.lastSeenAt || 0)
  const now = Date.now()
  return prev > 0 ? prev : now
}

// 返回“上一轮 lastSeenAt”（用于本次页面渲染判断），并把 lastSeenAt 更新为当前时间用于下一次。
/** @param {{ identityId?: unknown }} [options] */
export function touchPostsListSeen({ identityId } = {}) {
  return touchPostsListSeenSnapshot({ identityId }).baseline
}

/**
 * 用已加载的快照推进 lastSeenAt，避免为同一身份重复解析 localStorage。
 * @param {{ identityId?: unknown, snapshot?: PostsReadSnapshot, now?: number }} [options]
 * @returns {{ baseline: number, snapshot: PostsReadSnapshot }}
 */
export function touchPostsListSeenSnapshot({ identityId, snapshot, now = Date.now() } = {}) {
  const state = snapshot || loadState(identityId)
  const prev = Number(state.lastSeenAt || 0)
  const next = {
    lastSeenAt: now,
    items: pruneItems(state.items)
  }

  // 首次访问：不希望全量显示“未读”，因此 baseline 直接设为 now。
  const baseline = prev > 0 ? prev : now

  saveState(next, identityId)

  return { baseline, snapshot: next }
}

/**
 * 在当前快照上写入已读时间，不另行读取 localStorage。
 * @param {PostsReadSnapshot | undefined} snapshot
 * @param {unknown} postId
 * @param {{ at?: number }} [options]
 * @returns {PostsReadSnapshot}
 */
export function markPostReadInSnapshot(snapshot, postId, { at = Date.now() } = {}) {
  const state = snapshot || /** @type {PostsReadSnapshot} */ ({ lastSeenAt: 0, items: {} })
  const id = normalizeOpaqueId(postId)
  if (!id) return state

  const nextAt = Number(at || 0)
  if (!Number.isFinite(nextAt) || nextAt <= 0) return state

  const items = { ...(state.items || {}) }
  items[String(id)] = nextAt

  return {
    lastSeenAt: Number(state.lastSeenAt || 0),
    items: pruneItems(items)
  }
}

/**
 * @param {unknown} postId
 * @param {{ at?: number, identityId?: unknown, snapshot?: PostsReadSnapshot }} [options]
 * @returns {PostsReadSnapshot}
 */
export function markPostRead(postId, { at = Date.now(), identityId, snapshot } = {}) {
  const state = snapshot || loadState(identityId)
  const next = markPostReadInSnapshot(state, postId, { at })
  if (next === state) return state

  saveState(next, identityId)
  return next
}

/** @param {unknown} postId @param {{ identityId?: unknown, snapshot?: PostsReadSnapshot }} [options] */
export function getPostReadAt(postId, { identityId, snapshot } = {}) {
  const id = normalizeOpaqueId(postId)
  if (!id) return 0
  const state = snapshot || loadState(identityId)
  const v = Number(state?.items?.[String(id)] || 0)
  return Number.isFinite(v) ? v : 0
}
