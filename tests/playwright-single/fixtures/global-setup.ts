import fs from 'node:fs/promises'
import { chromium } from '@playwright/test'
import { accounts } from './accounts'
import { authStateDir, authStatePath, loginViaUi } from './auth'

export default async function globalSetup(): Promise<void> {
  await fs.mkdir(authStateDir, { recursive: true })
  const browser = await chromium.launch()
  try {
    for (const account of Object.values(accounts)) {
      const context = await browser.newContext()
      const page = await context.newPage()
      await loginViaUi(page, account)
      await context.storageState({ path: authStatePath(account.key) })
      await context.close()
    }
  } finally {
    await browser.close()
  }
}
