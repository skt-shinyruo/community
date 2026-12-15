import { expect, test as base } from '@playwright/test'
import { type TestAccount } from './accounts'
import { createApiErrorAudit } from './audit'
import { persistActiveAccount, rememberAccount } from './auth'
import { apiBaseUrl } from './helpers'

type AuthFixtures = {
  authAccount: TestAccount['key'] | null
}

export const test = base.extend<AuthFixtures>({
  authAccount: [null, { option: true }],
  page: async ({ page, context, authAccount }, use, testInfo) => {
    if (authAccount) {
      rememberAccount(context, authAccount)
    }
    const audit = createApiErrorAudit(apiBaseUrl)
    audit.attach(page)
    try {
      await use(page)
    } finally {
      await persistActiveAccount(context, authAccount)
    }
    const failures = audit.failures()
    if (failures.length > 0) {
      await testInfo.attach('single-error-audit.json', {
        body: JSON.stringify(failures, null, 2),
        contentType: 'application/json'
      })
    }
    expect(failures, 'unexpected single page/API errors').toEqual([])
  }
})

export { expect }
