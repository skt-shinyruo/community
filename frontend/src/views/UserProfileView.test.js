import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('../api/http', () => ({
  default: {
    get: vi.fn(),
    post: vi.fn(),
    put: vi.fn(),
    defaults: { baseURL: '' }
  }
}))

const {
  authData,
  authStoreHolder,
  blockUser,
  ensureUserSummaries,
  followUser,
  getFollowStatus,
  showToast,
  unblockUser,
  unfollowUser
} = vi.hoisted(() => ({
  authData: /** @type {{ accessToken: string, userId: string | number, authed: boolean, identityEpoch: number, identityUserId: string }} */ ({
    accessToken: '',
    userId: 0,
    authed: false,
    identityEpoch: 0,
    identityUserId: ''
  }),
  authStoreHolder: /** @type {{ current: object | null }} */ ({ current: null }),
  blockUser: vi.fn(),
  ensureUserSummaries: vi.fn(),
  followUser: vi.fn(),
  getFollowStatus: vi.fn(),
  showToast: vi.fn(),
  unblockUser: vi.fn(),
  unfollowUser: vi.fn()
}))

const authState = reactive(authData)
authStoreHolder.current = authState

vi.mock('../stores/auth', () => ({
  useAuthStore: () => authStoreHolder.current
}))

vi.mock('../stores/postMetaCache', () => ({
  usePostMetaCacheStore: () => ({
    ensureUserSummaries
  })
}))

const socialPrefsState = reactive({
  blockedSet: new Set(),
  ensureBlocked: vi.fn().mockResolvedValue(undefined),
  clear: vi.fn()
})
vi.mock('../stores/socialPrefs', () => ({
  useSocialPrefsStore: () => socialPrefsState
}))

vi.mock('../stores/taxonomy', () => ({
  useTaxonomyStore: () => ({
    categoriesById: new Map(),
    ensureCategories: vi.fn()
  })
}))

vi.mock('../api/services/socialService', () => ({
  followUser,
  unfollowUser,
  getFollowStatus
}))

vi.mock('../api/services/blockService', () => ({
  blockUser,
  unblockUser
}))

vi.mock('../ui/toastService', () => ({
  showToast,
  showErrorToast: (_error, payload) => showToast(payload)
}))

vi.mock('../utils/time', () => ({
  formatTime: vi.fn(() => ''),
  formatTimeAgo: vi.fn(() => '')
}))

import UserProfileView from './UserProfileView.vue'
import http from '../api/http'

function okResult(data, traceId = 'trace-user') {
  return {
    data: {
      code: 0,
      message: '',
      data,
      traceId
    }
  }
}

function deferred() {
  /** @type {{ resolve?: (value: unknown) => void, reject?: (reason?: unknown) => void }} */
  const handles = {}
  const promise = new Promise((resolvePromise, rejectPromise) => {
    handles.resolve = resolvePromise
    handles.reject = rejectPromise
  })
  return {
    promise,
    // 构造器同步执行，句柄必已就绪；可选调用保持原语义。
    /** 解析 promise */
    resolve: (value) => handles.resolve?.(value),
    /** 拒绝 promise */
    reject: (reason) => handles.reject?.(reason)
  }
}

function mountProfile(userId) {
  return mount(UserProfileView, {
    props: { userId },
    global: {
      stubs: {
        RouterLink: {
          props: ['to'],
          template: '<a :data-to="typeof to === \'string\' ? to : JSON.stringify(to)"><slot /></a>'
        },
        UiBreadcrumb: true,
        ReportModal: true
      }
    }
  })
}

describe('UserProfileView route contract', () => {
  const userId = '11111111-1111-7111-8111-111111111111'

  beforeEach(() => {
    vi.mocked(http.get).mockReset()
    vi.mocked(http.post).mockReset()
    vi.mocked(blockUser).mockReset()
    vi.mocked(ensureUserSummaries).mockReset()
    vi.mocked(followUser).mockReset()
    vi.mocked(getFollowStatus).mockReset()
    vi.mocked(showToast).mockReset()
    vi.mocked(unblockUser).mockReset()
    vi.mocked(unfollowUser).mockReset()
    vi.mocked(socialPrefsState.ensureBlocked).mockReset()
    socialPrefsState.clear.mockReset()
    authState.accessToken = ''
    authState.userId = 0
    authState.authed = false
    authState.identityEpoch = 0
    authState.identityUserId = ''
    socialPrefsState.blockedSet = new Set()
    vi.mocked(ensureUserSummaries).mockResolvedValue({})
    vi.mocked(getFollowStatus).mockResolvedValue({ data: false, traceId: 'trace-follow-status' })
    vi.mocked(followUser).mockResolvedValue({ traceId: 'trace-follow' })
    vi.mocked(unfollowUser).mockResolvedValue({ traceId: 'trace-unfollow' })
    vi.mocked(blockUser).mockResolvedValue({ traceId: 'trace-block' })
    vi.mocked(unblockUser).mockResolvedValue({ traceId: 'trace-unblock' })
    vi.mocked(socialPrefsState.ensureBlocked).mockResolvedValue(undefined)
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${userId}`) {
        return Promise.resolve(
          okResult({
            id: userId,
            username: 'alice'
          })
        )
      }
      if (url === `/api/users/${userId}/recent-posts`) return Promise.resolve(okResult([]))
      if (url === `/api/users/${userId}/recent-comments`) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })
  })

  it('declares userId as an explicit prop for route-prop pages', () => {
    expect(/** @type {{ props?: Record<string, unknown> }} */ (UserProfileView).props).toBeTruthy()
    expect(/** @type {{ props?: Record<string, unknown> }} */ (UserProfileView).props?.userId).toBeTruthy()
  })

  it('publishes only the page model, intent actions and lifecycle', async () => {
    const wrapper = mountProfile(userId)

    expect(Object.keys(wrapper.vm.actions).sort()).toEqual([
      'closeReport',
      'follow',
      'openReport',
      'reload',
      'toggleBlocked',
      'unfollow'
    ])
    expect(Object.keys(wrapper.vm.lifecycle).sort()).toEqual(['mount', 'unmount'])
    expect(wrapper.vm.model).toMatchObject({ userId, loading: true })
    await wrapper.vm.$nextTick()
    expect(wrapper.find('.ui-skeleton').exists()).toBe(true)
  })

  it('recovers from an initial load failure through the retry action', async () => {
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${userId}`) return Promise.reject(new Error('profile unavailable'))
      if (url === `/api/users/${userId}/recent-posts`) return Promise.resolve(okResult([]))
      if (url === `/api/users/${userId}/recent-comments`) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })

    const wrapper = mountProfile(userId)
    await flushPromises()
    expect(wrapper.vm.model.error).toBe('profile unavailable')
    expect(wrapper.text()).toContain('profile unavailable')

    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${userId}`) {
        return Promise.resolve(okResult({ id: userId, username: 'alice' }))
      }
      if (url === `/api/users/${userId}/recent-posts`) return Promise.resolve(okResult([]))
      if (url === `/api/users/${userId}/recent-comments`) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })

    const retry = wrapper.findAll('button').find((button) => button.text() === '重试')
    expect(retry).toBeTruthy()
    if (!retry) throw new Error('retry button missing')
    await retry.trigger('click')
    await flushPromises()

    expect(wrapper.vm.model.error).toBe('')
    expect(wrapper.vm.model.profile).toMatchObject({ id: userId, username: 'alice' })
    expect(wrapper.text()).toContain('alice')
  })

  it('keeps the profile usable when optional activity and relationship requests fail', async () => {
    authState.accessToken = 'viewer-token'
    authState.userId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    authState.authed = true
    authState.identityUserId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${userId}`) {
        return Promise.resolve(okResult({ id: userId, username: 'alice' }))
      }
      if (url === `/api/users/${userId}/recent-posts`) return Promise.reject(new Error('posts unavailable'))
      if (url === `/api/users/${userId}/recent-comments`) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })
    vi.mocked(getFollowStatus).mockRejectedValue(new Error('relationship unavailable'))

    const wrapper = mountProfile(userId)
    await flushPromises()

    expect(wrapper.vm.model.profile).toMatchObject({ id: userId, username: 'alice' })
    expect(wrapper.vm.model.recentPosts).toEqual([])
    expect(wrapper.vm.model.followStatusState).toBe('error')
    expect(wrapper.vm.model.error).toBe('')
  })

  it('hides sign-in user-level ui and falls back to wallet-oriented public profile copy when new fields are absent', async () => {
    const wrapper = mount(UserProfileView, {
      props: {
        userId
      },
      global: {
        stubs: {
          RouterLink: {
            template: '<a><slot /></a>'
          },
          UiBreadcrumb: true,
          ReportModal: true
        }
      }
    })

    await flushPromises()
    await flushPromises()

    expect(vi.mocked(http.get).mock.calls.map(([url]) => url)).toEqual([
      `/api/users/${userId}`,
      `/api/users/${userId}/recent-posts`,
      `/api/users/${userId}/recent-comments`
    ])
    expect(wrapper.text()).toContain('钱包资产')
    expect(wrapper.text()).toContain('未公开')
    expect(wrapper.text()).not.toContain('钱包页为准')
    expect(wrapper.text()).not.toContain('当前主页还未接入真实钱包余额')
    expect(wrapper.text()).not.toContain('用户等级 LV')
    expect(wrapper.text()).not.toContain('签到用户等级')
    expect(wrapper.text()).not.toContain('250 分')
    expect(wrapper.text()).not.toContain('LV 3')
    expect(wrapper.text()).not.toContain('积分等级')
    expect(wrapper.text()).not.toContain('NaN')
  })

  it('renders a compact identity header with bounded long profile text', async () => {
    const longUsername = '1654388696@qq.com'
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${userId}`) {
        return Promise.resolve(
          okResult({
            id: userId,
            username: longUsername,
            showUserLevel: true,
            userLevel: 1,
            signInDaysInWindow: 0
          })
        )
      }
      if (url === `/api/users/${userId}/recent-posts`) return Promise.resolve(okResult([]))
      if (url === `/api/users/${userId}/recent-comments`) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })

    const wrapper = mount(UserProfileView, {
      props: {
        userId
      },
      global: {
        stubs: {
          RouterLink: {
            template: '<a><slot /></a>'
          },
          UiBreadcrumb: true,
          ReportModal: true
        }
      }
    })

    await flushPromises()
    await flushPromises()

    expect(wrapper.find('.profile-cover-sheet').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('Member Snapshot')

    const name = wrapper.find('.profile-name')
    expect(name.text()).toBe(longUsername)
    expect(name.attributes('title')).toBe(longUsername)
    expect(name.classes()).toContain('profile-text-wrap')

    const meta = wrapper.find('.profile-id-value')
    expect(meta.text()).toBe('11111111...1111')
    expect(meta.text()).not.toBe(userId)
    expect(meta.attributes('title')).toBe(userId)
    expect(meta.classes()).toContain('profile-text-wrap')

    expect(wrapper.text()).toContain('暂无公开动态')
    expect(wrapper.findAll('.profile-signal-card')).toHaveLength(0)
  })

  it('routes private messages to the canonical conversation id from current and profile UUIDs', async () => {
    const profileUserId = '00000000-0000-0000-0000-000000000000'
    const me = '80000000-0000-0000-0000-000000000000'
    authState.accessToken = 'token'
    authState.userId = me
    authState.authed = true

    const wrapper = mount(UserProfileView, {
      props: {
        userId: profileUserId
      },
      global: {
        stubs: {
          RouterLink: {
            props: ['to'],
            template: '<a :data-to="typeof to === \'string\' ? to : JSON.stringify(to)"><slot /></a>'
          },
          UiBreadcrumb: true,
          ReportModal: true
        }
      }
    })

    await flushPromises()
    await flushPromises()

    const messageLink = wrapper.find('.profile-message-link')
    expect(messageLink.attributes('data-to')).toBe(`/messages/${me}_${profileUserId}`)
  })

  it('commits profile, recent activity and follow status from one route snapshot', async () => {
    const previousUserId = '22222222-2222-7222-8222-222222222222'
    const currentUserId = '33333333-3333-7333-8333-333333333333'
    const viewerId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    const previousProfileRequest = deferred()
    const previousFollowRequest = deferred()
    authState.accessToken = 'viewer-token'
    authState.userId = viewerId
    authState.authed = true
    authState.identityUserId = viewerId

    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${previousUserId}`) return previousProfileRequest.promise
      if (url === `/api/users/${previousUserId}/recent-posts`) {
        return Promise.resolve(okResult([{ id: 'aaaaaaaa-1111-7111-8111-111111111111', title: 'previous post' }], 'trace-previous-posts'))
      }
      if (url === `/api/users/${previousUserId}/recent-comments`) {
        return Promise.resolve(okResult([], 'trace-previous-comments'))
      }
      if (url === `/api/users/${currentUserId}`) {
        return Promise.resolve(okResult({ id: currentUserId, username: 'current profile' }, 'trace-current-profile'))
      }
      if (url === `/api/users/${currentUserId}/recent-posts`) {
        return Promise.resolve(okResult([{ id: 'bbbbbbbb-2222-7222-8222-222222222222', title: 'current post' }], 'trace-current-posts'))
      }
      if (url === `/api/users/${currentUserId}/recent-comments`) {
        return Promise.resolve(okResult([], 'trace-current-comments'))
      }
      return Promise.resolve(okResult({}))
    })
    vi.mocked(getFollowStatus).mockImplementation((_entityType, targetId) => {
      if (targetId === previousUserId) return previousFollowRequest.promise
      return Promise.resolve({ data: true, traceId: 'trace-current-follow' })
    })

    const wrapper = mountProfile(previousUserId)
    await flushPromises()
    const requestedBeforeRouteChange = vi.mocked(http.get).mock.calls.map(([url]) => url)
    expect(requestedBeforeRouteChange).toContain(`/api/users/${previousUserId}/recent-posts`)
    expect(requestedBeforeRouteChange).toContain(`/api/users/${previousUserId}/recent-comments`)

    await wrapper.setProps({ userId: currentUserId })
    await flushPromises()
    expect(wrapper.vm.model.profile).toMatchObject({ id: currentUserId, username: 'current profile' })
    expect(wrapper.vm.model.recentPosts.map((post) => post.title)).toEqual(['current post'])
    expect(wrapper.vm.model.followStatus).toBe(true)

    previousProfileRequest.resolve(okResult({ id: previousUserId, username: 'previous profile' }, 'trace-previous-profile'))
    previousFollowRequest.resolve({ data: false, traceId: 'trace-previous-follow' })
    await flushPromises()

    expect(wrapper.vm.model.profile).toMatchObject({ id: currentUserId, username: 'current profile' })
    expect(wrapper.vm.model.recentPosts.map((post) => post.title)).toEqual(['current post'])
    expect(wrapper.vm.model.followStatus).toBe(true)
  })

  it('discards an old viewer follow-status response after the account changes', async () => {
    const profileUserId = '44444444-4444-7444-8444-444444444444'
    const previousViewerId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    const currentViewerId = 'bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb'
    const previousFollowRequest = deferred()
    authState.accessToken = 'previous-token'
    authState.userId = previousViewerId
    authState.authed = true
    authState.identityUserId = previousViewerId
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${profileUserId}`) {
        return Promise.resolve(okResult({ id: profileUserId, username: 'profile' }, 'trace-profile'))
      }
      if (url === `/api/users/${profileUserId}/recent-posts`) return Promise.resolve(okResult([]))
      if (url === `/api/users/${profileUserId}/recent-comments`) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })
    getFollowStatus
      .mockImplementationOnce(() => previousFollowRequest.promise)
      .mockResolvedValue({ data: true, traceId: 'trace-current-viewer-follow' })

    const wrapper = mountProfile(profileUserId)
    await flushPromises()

    authState.accessToken = 'current-token'
    authState.userId = currentViewerId
    authState.authed = true
    authState.identityUserId = currentViewerId
    await flushPromises()
    expect(wrapper.vm.model.followStatus).toBe(true)

    previousFollowRequest.resolve({ data: false, traceId: 'trace-previous-viewer-follow' })
    await flushPromises()
    expect(wrapper.vm.model.followStatus).toBe(true)
  })

  it('does not refresh a new route with an old follow mutation result', async () => {
    const previousUserId = '55555555-5555-7555-8555-555555555555'
    const currentUserId = '66666666-6666-7666-8666-666666666666'
    const viewerId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    const followRequest = deferred()
    authState.accessToken = 'viewer-token'
    authState.userId = viewerId
    authState.authed = true
    authState.identityUserId = viewerId
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${previousUserId}`) {
        return Promise.resolve(okResult({ id: previousUserId, username: 'previous profile' }, 'trace-previous-profile'))
      }
      if (url === `/api/users/${currentUserId}`) {
        return Promise.resolve(okResult({ id: currentUserId, username: 'current profile' }, 'trace-current-profile'))
      }
      if (url.includes('/recent-posts') || url.includes('/recent-comments')) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })
    vi.mocked(getFollowStatus).mockImplementation((_entityType, targetId) => Promise.resolve({
      data: targetId === currentUserId,
      traceId: `trace-status-${targetId}`
    }))
    vi.mocked(followUser).mockImplementation(() => followRequest.promise)

    const wrapper = mountProfile(previousUserId)
    await flushPromises()
    const pendingFollow = wrapper.vm.actions.follow()
    await wrapper.vm.actions.follow()
    expect(followUser).toHaveBeenCalledTimes(1)
    expect(followUser).toHaveBeenCalledWith(3, previousUserId)

    await wrapper.setProps({ userId: currentUserId })
    await flushPromises()
    followRequest.resolve({ traceId: 'trace-stale-follow-mutation' })
    await pendingFollow
    await flushPromises()

    expect(wrapper.vm.model.profile).toMatchObject({ id: currentUserId, username: 'current profile' })
    expect(wrapper.vm.model.followStatus).toBe(true)
    expect(wrapper.vm.model.actionLoading).toBe(false)
    const profileRequests = vi.mocked(http.get).mock.calls
      .map(([url]) => url)
      .filter((url) => url === `/api/users/${previousUserId}` || url === `/api/users/${currentUserId}`)
    expect(profileRequests).toEqual([`/api/users/${previousUserId}`, `/api/users/${currentUserId}`])
  })

  it('updates follow state locally without refetching profile data', async () => {
    const profileUserId = '88888888-8888-7888-8888-888888888888'
    const viewerId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    authState.accessToken = 'viewer-token'
    authState.userId = viewerId
    authState.authed = true
    authState.identityUserId = viewerId
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${profileUserId}`) {
        return Promise.resolve(okResult({ id: profileUserId, username: 'alice', followerCount: 5 }))
      }
      if (url === `/api/users/${profileUserId}/recent-posts`) return Promise.resolve(okResult([]))
      if (url === `/api/users/${profileUserId}/recent-comments`) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })
    vi.mocked(getFollowStatus).mockResolvedValue({ data: false, traceId: 'trace-follow-status-false' })
    vi.mocked(followUser).mockResolvedValue({ traceId: 'trace-follow' })
    vi.mocked(unfollowUser).mockResolvedValue({ traceId: 'trace-unfollow' })

    const wrapper = mountProfile(profileUserId)
    await flushPromises()
    const initialGetCalls = vi.mocked(http.get).mock.calls.length

    await wrapper.vm.actions.follow()
    await flushPromises()

    expect(followUser).toHaveBeenCalledWith(3, profileUserId)
    expect(wrapper.vm.model.followStatus).toBe(true)
    expect(wrapper.vm.model.followStatusState).toBe('ready')
    expect(wrapper.vm.model.profile.followerCount).toBe(6)
    expect(vi.mocked(http.get).mock.calls.length).toBe(initialGetCalls)

    await wrapper.vm.actions.unfollow()
    await flushPromises()

    expect(unfollowUser).toHaveBeenCalledWith(3, profileUserId)
    expect(wrapper.vm.model.followStatus).toBe(false)
    expect(wrapper.vm.model.profile.followerCount).toBe(5)
    expect(vi.mocked(http.get).mock.calls.length).toBe(initialGetCalls)
  })

  it('does not apply an old block mutation to a replacement account', async () => {
    const profileUserId = '77777777-7777-7777-8777-777777777777'
    const previousViewerId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    const currentViewerId = 'bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb'
    const blockRequest = deferred()
    authState.accessToken = 'previous-token'
    authState.userId = previousViewerId
    authState.authed = true
    authState.identityUserId = previousViewerId
    vi.mocked(http.get).mockImplementation((url) => {
      if (url === `/api/users/${profileUserId}`) {
        return Promise.resolve(okResult({ id: profileUserId, username: 'profile' }))
      }
      if (url.includes('/recent-posts') || url.includes('/recent-comments')) return Promise.resolve(okResult([]))
      return Promise.resolve(okResult({}))
    })
    vi.mocked(blockUser).mockImplementation(() => blockRequest.promise)

    const wrapper = mountProfile(profileUserId)
    await flushPromises()
    const blockedLoadsBeforeSwitch = vi.mocked(socialPrefsState.ensureBlocked).mock.calls.length
    const pendingBlock = wrapper.vm.actions.toggleBlocked()
    expect(blockUser).toHaveBeenCalledWith(profileUserId)

    authState.accessToken = 'current-token'
    authState.userId = currentViewerId
    authState.authed = true
    authState.identityUserId = currentViewerId
    await flushPromises()
    expect(socialPrefsState.ensureBlocked).toHaveBeenCalledTimes(blockedLoadsBeforeSwitch + 1)

    blockRequest.resolve({ traceId: 'trace-stale-block' })
    await pendingBlock
    await flushPromises()
    expect(socialPrefsState.ensureBlocked).toHaveBeenCalledTimes(blockedLoadsBeforeSwitch + 1)
    expect(showToast).not.toHaveBeenCalled()
    expect(wrapper.vm.model.actionLoading).toBe(false)
    expect(wrapper.vm.model.error).toBe('')
  })

  it('shows a single success toast when blocking succeeds but the blocklist resync fails', async () => {
    authState.accessToken = 'viewer-token'
    authState.userId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'
    authState.authed = true
    authState.identityUserId = 'aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa'

    const wrapper = mountProfile(userId)
    await flushPromises()

    // 写操作成功、读侧屏蔽列表重同步失败：只出现成功 toast，不再叠加错误反馈。
    vi.mocked(socialPrefsState.ensureBlocked).mockRejectedValueOnce(new Error('blocklist unavailable'))
    await wrapper.vm.actions.toggleBlocked()
    await flushPromises()

    expect(blockUser).toHaveBeenCalledWith(userId)
    expect(socialPrefsState.ensureBlocked).toHaveBeenLastCalledWith(true, { silent: true })
    expect(showToast).toHaveBeenCalledTimes(1)
    expect(showToast).toHaveBeenCalledWith({ type: 'success', text: '已屏蔽该用户' })
    expect(wrapper.vm.model.error).toBe('')
  })
})
