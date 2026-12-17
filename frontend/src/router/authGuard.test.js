import { describe, it, expect, beforeEach, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

import { authGuard } from './authGuard'
import { ensureSessionReady, shouldBootstrapSession } from '../auth/session'
import { useAuthStore } from '../stores/auth'

vi.mock('../auth/session', () => ({
  ensureSessionReady: vi.fn(),
  shouldBootstrapSession: vi.fn()
}))

describe('authGuard', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    vi.mocked(shouldBootstrapSession).mockReturnValue(false)
  })

  it('should attempt silent restore for protected routes even when there is no token or session hint', async () => {
    const auth = useAuthStore()
    auth.clear()
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'anonymous' })

    const to = { name: 'settings', fullPath: '/settings', meta: { requiresAuth: true } }
    const result = await authGuard(to)
    expect(result).toEqual({ name: 'login', query: { redirect: '/settings' } })
    expect(ensureSessionReady).toHaveBeenCalledTimes(1)
  })

  it('keeps the settings section deep link in the login redirect for anonymous visits', async () => {
    const auth = useAuthStore()
    auth.clear()
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'anonymous' })

    const to = { name: 'settings', fullPath: '/settings?section=addresses', meta: { requiresAuth: true } }
    const result = await authGuard(to)
    expect(result).toEqual({ name: 'login', query: { redirect: '/settings?section=addresses' } })
  })

  it('should attempt session restore for protected routes when a previous session hint exists', async () => {
    const auth = useAuthStore()
    auth.clear()
    vi.mocked(shouldBootstrapSession).mockReturnValue(true)
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'anonymous' })

    const to = { name: 'notices', fullPath: '/notices', meta: { requiresAuth: true } }
    const result = await authGuard(to)
    expect(result).toEqual({ name: 'login', query: { redirect: '/notices' } })
    expect(ensureSessionReady).toHaveBeenCalledTimes(1)
  })

  it('should allow when route requires auth and token exists', async () => {
    const auth = useAuthStore()
    auth.installSession({ accessToken: 't1' })
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'ready' })

    const to = { name: 'settings', fullPath: '/settings', meta: { requiresAuth: true } }
    const result = await authGuard(to)
    expect(result).toBeUndefined()
  })

  it('should redirect away from login when already logged in', async () => {
    const auth = useAuthStore()
    auth.installSession({ accessToken: 't1' })
    vi.mocked(shouldBootstrapSession).mockReturnValue(true)
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'ready' })

    const to = { name: 'login', meta: {} }
    const result = await authGuard(to)
    expect(result).toEqual({ name: 'posts' })
  })

  it('should not attempt session restore on login when there is no token and no session hint', async () => {
    const auth = useAuthStore()
    auth.clear()

    const to = { name: 'login', meta: {} }
    const result = await authGuard(to)
    expect(result).toBeUndefined()
    expect(ensureSessionReady).not.toHaveBeenCalled()
  })

  it('should not redirect to forbidden when loading authorities fails', async () => {
    const auth = useAuthStore()
    auth.installSession({ accessToken: 't1' })
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'error' })

    const to = {
      name: 'walletAdmin',
      fullPath: '/admin/wallet',
      meta: { requiresAuth: true, roles: ['ROLE_ADMIN'] }
    }
    const result = await authGuard(to)
    expect(result).toBe(false)
  })

  it('should allow auth-only route when profile loading is temporarily unavailable', async () => {
    const auth = useAuthStore()
    auth.installSession({ accessToken: 't1' })
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'error' })

    const to = {
      name: 'settings',
      fullPath: '/settings',
      meta: { requiresAuth: true }
    }
    const result = await authGuard(to)
    expect(result).toBeUndefined()
  })

  it('should await session restore once for the first public route when bootstrap is possible', async () => {
    vi.mocked(shouldBootstrapSession).mockReturnValue(true)
    vi.mocked(ensureSessionReady).mockResolvedValue({ state: 'anonymous' })

    const result = await authGuard({ name: 'posts', fullPath: '/', meta: {} })
    const second = await authGuard({ name: 'search', fullPath: '/search', meta: {} })

    expect(result).toBeUndefined()
    expect(second).toBeUndefined()
    expect(ensureSessionReady).toHaveBeenCalledTimes(1)
  })

  it('should not await session restore for public routes when bootstrap is not possible', async () => {
    const result = await authGuard({ name: 'posts', fullPath: '/', meta: {} })

    expect(result).toBeUndefined()
    expect(ensureSessionReady).not.toHaveBeenCalled()
  })
})
