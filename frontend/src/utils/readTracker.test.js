// @vitest-environment jsdom

import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  getPostReadAt,
  getPostsReadStorageKey,
  loadPostsReadSnapshot,
  markPostRead,
  touchPostsListSeenSnapshot
} from './readTracker'

describe('readTracker identity scope', () => {
  beforeEach(() => {
    window.localStorage.clear()
  })

  it('keeps per-post read history isolated between accounts', () => {
    markPostRead('post-1', { at: 100, identityId: 'user-a' })
    markPostRead('post-1', { at: 200, identityId: 'user-b' })

    expect(getPostReadAt('post-1', { identityId: 'user-a' })).toBe(100)
    expect(getPostReadAt('post-1', { identityId: 'user-b' })).toBe(200)
    expect(getPostReadAt('post-1')).toBe(0)
  })

  it('derives card reads and marks from one identity snapshot without re-reading storage', () => {
    markPostRead('post-1', { at: 100, identityId: 'user-a' })
    const snapshot = loadPostsReadSnapshot({ identityId: 'user-a' })
    const storageKey = getPostsReadStorageKey('user-a')
    const getItemSpy = vi.spyOn(Storage.prototype, 'getItem')
    try {
      expect(getPostReadAt('post-1', { snapshot })).toBe(100)
      const next = markPostRead('post-2', { at: 200, identityId: 'user-a', snapshot })
      expect(getPostReadAt('post-2', { snapshot: next })).toBe(200)
      expect(getPostReadAt('post-1', { snapshot: next })).toBe(100)
      expect(getItemSpy.mock.calls.filter(([key]) => key === storageKey)).toHaveLength(0)
    } finally {
      getItemSpy.mockRestore()
    }
  })

  it('advances lastSeenAt from a loaded snapshot and returns the previous baseline', () => {
    markPostRead('post-1', { at: 100, identityId: 'user-a' })
    const snapshot = loadPostsReadSnapshot({ identityId: 'user-a' })
    const result = touchPostsListSeenSnapshot({
      identityId: 'user-a',
      snapshot: { ...snapshot, lastSeenAt: 250 },
      now: 500
    })

    expect(result.baseline).toBe(250)
    expect(result.snapshot.lastSeenAt).toBe(500)
    expect(result.snapshot.items['post-1']).toBe(100)
    expect(loadPostsReadSnapshot({ identityId: 'user-a' })).toMatchObject({
      lastSeenAt: 500,
      items: { 'post-1': 100 }
    })
  })

})
