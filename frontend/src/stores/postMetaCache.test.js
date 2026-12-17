import { describe, it, expect, beforeEach, vi, afterEach } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

const { batchUserSummary, getLikeCounts, getLikeStatuses } = vi.hoisted(() => ({
  batchUserSummary: vi.fn(),
  getLikeCounts: vi.fn(),
  getLikeStatuses: vi.fn()
}))

vi.mock('../api/services/userService', () => ({
  batchUserSummary
}))

vi.mock('../api/services/socialService', () => ({
  getLikeCounts,
  getLikeStatuses
}))

import { useAuthStore } from './auth'
import { usePostMetaCacheStore } from './postMetaCache'

describe('stores/postMetaCache', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    batchUserSummary.mockReset()
    getLikeCounts.mockReset()
    getLikeStatuses.mockReset()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('should keep likeCount and expire within short TTL', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(0))

    const store = usePostMetaCacheStore()
    store.setLikeCount(1, 100, 5)

    expect(store.getLikeCount(1, 100)).toBe(5)

    vi.advanceTimersByTime(29_000)
    expect(store.getLikeCount(1, 100)).toBe(5)

    vi.advanceTimersByTime(2_000)
    expect(store.getLikeCount(1, 100)).toBeNull()
  })

  it('should keep likeStatus and clear on auth change', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(0))

    const store = usePostMetaCacheStore()
    store.setLikeStatus(1, 200, true)

    expect(store.getLikeStatus(1, 200)).toBe(true)

    store.clearLikeStatuses()
    expect(store.getLikeStatus(1, 200)).toBeNull()
  })

  it('should cache user summaries by UUID string ids', async () => {
    const userId = '11111111-1111-7111-8111-111111111111'
    const summary = { id: userId, username: 'alice' }
    batchUserSummary.mockResolvedValue({
      data: [summary],
      traceId: 'trace-user-summary'
    })

    const store = usePostMetaCacheStore()
    const users = await store.ensureUserSummaries([userId, userId, null])

    expect(batchUserSummary).toHaveBeenCalledWith([userId])
    expect(users).toEqual({
      [userId]: summary
    })
  })

  it('should reject like count responses that omit requested entity ids', async () => {
    const entityId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    getLikeCounts.mockResolvedValue({
      data: {},
      traceId: 'trace-like-counts'
    })

    const store = usePostMetaCacheStore()

    await expect(store.ensureLikeCounts(1, [entityId])).rejects.toThrow(`点赞数缺少实体 ${entityId}`)
  })

  it('should reuse in-flight metadata requests across concurrent callers', async () => {
    const userId = '11111111-1111-7111-8111-111111111111'
    const viewerId = '22222222-2222-7222-8222-222222222222'
    const entityId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    /** @type {{ users?: (value: unknown) => void, counts?: (value: unknown) => void, statuses?: (value: unknown) => void }} */
    const pending = {}
    batchUserSummary.mockImplementationOnce(() => new Promise((resolve) => { pending.users = resolve }))
    getLikeCounts.mockImplementationOnce(() => new Promise((resolve) => { pending.counts = resolve }))
    getLikeStatuses.mockImplementationOnce(() => new Promise((resolve) => { pending.statuses = resolve }))
    useAuthStore().installSession({
      accessToken: 'token',
      me: { userId: viewerId }
    })

    const store = usePostMetaCacheStore()
    const userWaitA = store.ensureUserSummaries([userId])
    const userWaitB = store.ensureUserSummaries([userId])
    const countWaitA = store.ensureLikeCounts(1, [entityId])
    const countWaitB = store.ensureLikeCounts(1, [entityId])
    const statusWaitA = store.ensureLikeStatuses(1, [entityId])
    const statusWaitB = store.ensureLikeStatuses(1, [entityId])

    expect(batchUserSummary).toHaveBeenCalledTimes(1)
    expect(getLikeCounts).toHaveBeenCalledTimes(1)
    expect(getLikeStatuses).toHaveBeenCalledTimes(1)

    pending.users?.({ data: [{ id: userId, username: 'alice' }], traceId: 'trace-users' })
    pending.counts?.({ data: { [entityId]: 7 }, traceId: 'trace-counts' })
    pending.statuses?.({ data: { [entityId]: true }, traceId: 'trace-statuses' })

    const [usersA, usersB] = await Promise.all([userWaitA, userWaitB])
    const [countsA, countsB] = await Promise.all([countWaitA, countWaitB])
    const [statusesA, statusesB] = await Promise.all([statusWaitA, statusWaitB])
    expect(usersA).toEqual({ [userId]: { id: userId, username: 'alice' } })
    expect(usersB).toEqual(usersA)
    expect(countsA).toEqual({ [entityId]: 7 })
    expect(countsB).toEqual(countsA)
    expect(statusesA).toEqual({ [entityId]: true })
    expect(statusesB).toEqual(statusesA)
  })

  it('should reject like status responses that omit requested entity ids', async () => {
    const entityId = 'bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb'
    getLikeStatuses.mockResolvedValue({
      data: {},
      traceId: 'trace-like-statuses'
    })

    const store = usePostMetaCacheStore()

    await expect(store.ensureLikeStatuses(1, [entityId])).rejects.toThrow(`点赞状态缺少实体 ${entityId}`)
  })

  it('should discard an old identity response and reload statuses for the current user', async () => {
    const entityId = 'cccccccc-cccc-7ccc-8ccc-cccccccccccc'
    // 执行器同步完成赋值；用对象包装让类型系统看到确定赋值。
    /** @type {{ resolve?: (page: { data: Record<string, boolean>, traceId: string }) => void }} */
    const oldRequest = {}
    getLikeStatuses
      .mockImplementationOnce(() => new Promise((resolve) => {
        oldRequest.resolve = resolve
      }))
      .mockResolvedValueOnce({ data: { [entityId]: false }, traceId: 'user-b' })

    const auth = useAuthStore()
    auth.installSession({
      accessToken: 'token-a',
      me: { userId: 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa' }
    })
    const store = usePostMetaCacheStore()
    const pending = store.ensureLikeStatuses(1, [entityId])

    auth.installSession({
      accessToken: 'token-b',
      me: { userId: 'bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb' }
    })
    oldRequest.resolve?.({ data: { [entityId]: true }, traceId: 'user-a' })

    await expect(pending).resolves.toEqual({ [entityId]: false })
    expect(getLikeStatuses).toHaveBeenCalledTimes(2)
    expect(store.getLikeStatus(1, entityId)).toBe(false)
  })
})
