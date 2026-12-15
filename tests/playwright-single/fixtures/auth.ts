import fs from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, type BrowserContext, type Page } from '@playwright/test'
import { type TestAccount } from './accounts'
import { appUrl, webBaseUrl } from './helpers'

const sessionHintKey = 'community.session.hint'
export const authStateDir = fileURLToPath(new URL('../.auth/', import.meta.url))

type StorageState = {
  cookies: Array<{
    name: string
    value: string
    domain: string
    path: string
    expires: number
    httpOnly: boolean
    secure: boolean
    sameSite?: 'Strict' | 'Lax' | 'None'
  }>
  origins: Array<{
    origin: string
    localStorage: Array<{ name: string; value: string }>
  }>
}

const activeAccounts = new WeakMap<BrowserContext, TestAccount['key']>()

export function authStatePath(key: TestAccount['key']): string {
  return path.join(authStateDir, `${key}.json`)
}

export function rememberAccount(context: BrowserContext, key: TestAccount['key']): void {
  activeAccounts.set(context, key)
}

export async function persistActiveAccount(
  context: BrowserContext,
  fallback: TestAccount['key'] | null = null
): Promise<void> {
  const key = activeAccounts.get(context) ?? fallback
  if (!key) return
  await fs.mkdir(authStateDir, { recursive: true })
  await context.storageState({ path: authStatePath(key) })
}

export async function loginViaUi(page: Page, account: TestAccount): Promise<void> {
  const logoutButton = page.getByRole('button', { name: '登出' })
  if (await logoutButton.count()) {
    await logoutButton.click()
  }
  await page.goto(appUrl('/auth/login'))
  await expect(page.getByRole('textbox', { name: '用户名', exact: true })).toBeVisible()
  await page.getByRole('textbox', { name: '用户名', exact: true }).fill(account.username)
  await page.getByRole('textbox', { name: '密码', exact: true }).fill(account.password)
  await page.getByRole('button', { name: '登录' }).click()
  await expect(page).toHaveURL(/#\/posts/)
  await expect(page.getByText(account.username).first()).toBeVisible()
}

/**
 * Switch the current page to an account state captured once by global setup.
 * Refresh-token rotation keeps updating the state file, so this never replays
 * a consumed refresh token.
 */
export async function useAccount(page: Page, account: TestAccount): Promise<void> {
  const context = page.context()
  const previous = activeAccounts.get(context)
  if (previous && previous !== account.key) {
    await persistActiveAccount(context, previous)
  }

  const state = JSON.parse(await fs.readFile(authStatePath(account.key), 'utf8')) as StorageState
  const webOrigin = new URL(webBaseUrl).origin
  if (new URL(page.url()).origin !== webOrigin) {
    await page.goto(appUrl('/404'))
  }

  await context.clearCookies()
  if (state.cookies.length > 0) {
    await context.addCookies(state.cookies)
  }
  const localStorageEntries = state.origins.find((entry) => entry.origin === webOrigin)?.localStorage ?? []
  await page.evaluate(({ hintKey, entries }) => {
    localStorage.clear()
    localStorage.setItem(hintKey, '1')
    for (const entry of entries) {
      localStorage.setItem(entry.name, entry.value)
    }
  }, { hintKey: sessionHintKey, entries: localStorageEntries })

  rememberAccount(context, account.key)
  await page.goto('about:blank')
  await page.goto(appUrl('/posts'))
  await expect(page.getByText(account.username).first()).toBeVisible()
}
