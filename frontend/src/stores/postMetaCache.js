import { defineStore } from 'pinia'
import { batchUserSummary } from '../api/services/userService'
import { getLikeCounts, getLikeStatuses } from '../api/services/socialService'
import { useAuthStore } from './auth'
import { identityScope } from './identityScope'
import { normalizeOpaqueId, normalizeOpaqueIds } from '../utils/opaqueId'

// TTL 约定：
// - 用户摘要：变化相对不频繁，可缓存更久
// - 点赞计数/状态：为了减少“写后立即刷新看到旧投影”的感知不一致，TTL 保持更短
const USER_TTL_MS = 60 * 1000
const LIKE_TTL_MS = 30 * 1000

const userInflight = new Map()
const likeCountInflight = new Map()
const likeStatusInflight = new Map()

function isFresh(entry) {
  return entry && typeof entry.expiresAt === 'number' && entry.expiresAt > Date.now()
}

function likeKey(entityType, entityId) {
  return `${Number(entityType || 0)}:${normalizeOpaqueId(entityId)}`
}

function scopedLikeStatusKey(scope, entityType, entityId) {
  return `${scope}:${likeKey(entityType, entityId)}`
}

function startTracked(inflight, keys, task) {
  const promise = Promise.resolve(task())
  const tracked = promise.finally(() => {
    for (const key of keys) {
      if (inflight.get(key) === tracked) inflight.delete(key)
    }
  })
  for (const key of keys) inflight.set(key, tracked)
  return tracked
}

export const usePostMetaCacheStore = defineStore('postMetaCache', {
  state: () => ({
    users: {}, // id -> { value, expiresAt }
    likeCounts: {}, // "entityType:entityId" -> { value, expiresAt }
    likeStatuses: {}, // "entityType:entityId" -> { value, expiresAt }
    likeStatusScope: ''
  }),
  actions: {
    syncLikeStatusScope() {
      const scope = identityScope(useAuthStore())
      if (this.likeStatusScope !== scope) {
        this.likeStatuses = {}
        this.likeStatusScope = scope
      }
      return scope
    },
    clearLikeStatuses() {
      this.likeStatuses = {}
    },
    getLikeCount(entityType, entityId) {
      const k = likeKey(entityType, entityId)
      const entry = this.likeCounts[k]
      if (isFresh(entry)) return Number(entry.value || 0)
      return null
    },
    getLikeStatus(entityType, entityId) {
      this.syncLikeStatusScope()
      const k = likeKey(entityType, entityId)
      const entry = this.likeStatuses[k]
      if (isFresh(entry)) return !!entry.value
      return null
    },
    setLikeCount(entityType, entityId, value) {
      const k = likeKey(entityType, entityId)
      this.likeCounts[k] = { value: Number(value || 0), expiresAt: Date.now() + LIKE_TTL_MS }
    },
    setLikeStatus(entityType, entityId, value) {
      this.syncLikeStatusScope()
      const k = likeKey(entityType, entityId)
      this.likeStatuses[k] = { value: !!value, expiresAt: Date.now() + LIKE_TTL_MS }
    },

    async ensureUserSummaries(userIds) {
      const ids = normalizeOpaqueIds(userIds, { max: 200 })
      if (ids.length === 0) return {}

      const missing = []
      for (const id of ids) {
        if (!isFresh(this.users[id])) missing.push(id)
      }

      if (missing.length > 0) {
        const waits = []
        const toFetch = []
        for (const id of missing) {
          const existing = userInflight.get(id)
          if (existing) waits.push(existing)
          else toFetch.push(id)
        }
        if (toFetch.length > 0) {
          waits.push(startTracked(userInflight, toFetch, async () => {
            const { data } = await batchUserSummary(toFetch)
            const t = Date.now()
            if (Array.isArray(data)) {
              for (const u of data) {
                const id = normalizeOpaqueId(u?.id)
                if (!id) continue
                this.users[id] = { value: u, expiresAt: t + USER_TTL_MS }
              }
            }
          }))
        }
        await Promise.all(waits)
      }

      const out = {}
      for (const id of ids) {
        const entry = this.users[id]
        if (isFresh(entry)) out[id] = entry.value
      }
      return out
    },

    async ensureLikeCounts(entityType, entityIds) {
      const ids = normalizeOpaqueIds(entityIds, { max: 200 })
      if (ids.length === 0) return {}

      const missing = []
      for (const id of ids) {
        const k = likeKey(entityType, id)
        if (!isFresh(this.likeCounts[k])) missing.push(id)
      }

      if (missing.length > 0) {
        const waits = []
        const toFetch = []
        for (const id of missing) {
          const key = likeKey(entityType, id)
          const existing = likeCountInflight.get(key)
          if (existing) waits.push(existing)
          else toFetch.push(id)
        }
        if (toFetch.length > 0) {
          waits.push(startTracked(
            likeCountInflight,
            toFetch.map((id) => likeKey(entityType, id)),
            async () => {
              const { data } = await getLikeCounts(entityType, toFetch)
              const t = Date.now()
              for (const id of toFetch) {
                if (!Object.prototype.hasOwnProperty.call(data || {}, String(id))) {
                  throw new Error(`点赞数缺少实体 ${id}`)
                }
                const v = Number(data[String(id)])
                if (!Number.isFinite(v)) {
                  throw new Error(`点赞数非法 ${id}`)
                }
                this.likeCounts[likeKey(entityType, id)] = { value: v, expiresAt: t + LIKE_TTL_MS }
              }
            }
          ))
        }
        await Promise.all(waits)
      }

      const out = {}
      for (const id of ids) {
        const v = this.getLikeCount(entityType, id)
        if (typeof v === 'number') out[id] = v
      }
      return out
    },

    async ensureLikeStatuses(entityType, entityIds) {
      const ids = normalizeOpaqueIds(entityIds, { max: 200 })
      if (ids.length === 0) return {}
      const requestScope = this.syncLikeStatusScope()

      const missing = []
      for (const id of ids) {
        const k = likeKey(entityType, id)
        if (!isFresh(this.likeStatuses[k])) missing.push(id)
      }

      if (missing.length > 0) {
        const waits = []
        const toFetch = []
        for (const id of missing) {
          const key = scopedLikeStatusKey(requestScope, entityType, id)
          const existing = likeStatusInflight.get(key)
          if (existing) waits.push(existing)
          else toFetch.push(id)
        }
        if (toFetch.length > 0) {
          waits.push(startTracked(
            likeStatusInflight,
            toFetch.map((id) => scopedLikeStatusKey(requestScope, entityType, id)),
            async () => {
              const { data } = await getLikeStatuses(entityType, toFetch)
              if (this.syncLikeStatusScope() !== requestScope) return
              const t = Date.now()
              for (const id of toFetch) {
                if (!Object.prototype.hasOwnProperty.call(data || {}, String(id))) {
                  throw new Error(`点赞状态缺少实体 ${id}`)
                }
                const raw = data[String(id)]
                if (typeof raw !== 'boolean') {
                  throw new Error(`点赞状态非法 ${id}`)
                }
                this.likeStatuses[likeKey(entityType, id)] = { value: raw, expiresAt: t + LIKE_TTL_MS }
              }
            }
          ))
        }
        await Promise.all(waits)
      }
      if (this.syncLikeStatusScope() !== requestScope) {
        return this.ensureLikeStatuses(entityType, ids)
      }

      const out = {}
      for (const id of ids) {
        const v = this.getLikeStatus(entityType, id)
        if (typeof v === 'boolean') out[id] = v
      }
      return out
    }
  }
})
