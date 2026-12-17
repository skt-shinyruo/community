// 路由守卫：处理登录态与页面级权限（体验层），最终权限仍以后端为准。

import { ensureSessionReady, shouldBootstrapSession } from '../auth/session'
import { useAuthStore } from '../stores/auth'

const primedStores = new WeakSet()

async function primePublicSession(auth) {
  if (primedStores.has(auth)) {
    return
  }
  primedStores.add(auth)
  if (!shouldBootstrapSession({ auth })) {
    return
  }
  try {
    const session = await ensureSessionReady({ auth })
    if (session.state === 'anonymous') {
      auth.clear()
    }
  } catch {
    // 首屏公开页在 owner 暂时不可用时仍保持可用；受保护路由继续 fail closed。
  }
}

export async function authGuard(to) {
  const auth = useAuthStore()

  const requiresAuth = !!to.meta?.requiresAuth
  const roles = Array.isArray(to.meta?.roles) ? to.meta.roles : []
  const shouldResolveProtectedSession = requiresAuth || roles.length > 0
  const canAttemptSessionRestoreOnLogin = shouldBootstrapSession({ auth })

  if (!shouldResolveProtectedSession && to.name !== 'login') {
    await primePublicSession(auth)
    return
  }

  if (shouldResolveProtectedSession) {
    const session = await ensureSessionReady({ auth })
    if (session.state === 'anonymous') {
      auth.clear()
      return { name: 'login', query: { redirect: to.fullPath } }
    }
    if (session.state === 'error' && roles.length > 0) {
      return false
    }
  }

  if (to.name === 'login') {
    if (!canAttemptSessionRestoreOnLogin) {
      return
    }

    const session = await ensureSessionReady({ auth })
    if (session.state === 'ready' || (session.state === 'error' && auth.accessToken)) {
      return { name: 'posts' }
    }
    if (session.state === 'anonymous') {
      auth.clear()
    }
    return
  }

  if (roles.length === 0) {
    return
  }

  const authorities = auth.authorities || []
  const ok = roles.some((r) => authorities.includes(r))
  if (!ok) {
    return { name: 'forbidden' }
  }
}
