import { test, expect } from '@playwright/test';
import type { PersonalRecord } from '../src/lib/personal-model';

for (const origin of ['http://127.0.0.1:4322', 'http://127.0.0.1:4323']) {
  test(`extensionless APIs work without redirects at ${origin}`, async ({ request }) => {
    const account = await request.get(`${origin}/api/account`, { maxRedirects: 0 });
    expect(account.status()).toBe(200);
    expect(await account.json()).toEqual({ enabled: false, user: null });
    const auth = await request.post(`${origin}/api/auth/sign-in/social`, {
      data: { provider: 'google' }, maxRedirects: 0,
    });
    expect(auth.status()).toBe(503);
    expect(await auth.json()).toMatchObject({ error: expect.stringContaining('not configured') });
  });
}

test('reading stays public and disabled cloud login does not block local writing', async ({ page }) => {
  await page.goto('/system/learn/follow-one-request/');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Follow one request');
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  await page.goto('/login/');
  await expect(page.locator('#login-status')).toContainText('Cloud login is not configured yet');
  await expect(page.getByRole('button', { name: /Continue with Google/ })).toBeDisabled();
  await page.getByRole('link', { name: 'Continue with browser-local writing →', exact: true }).click();
  await expect(page.getByRole('button', { name: '+ New page', exact: true })).toBeEnabled();
});

test('cloud writing and explicit local import preserve guest data and never silently fall back', async ({ page }) => {
  let signedIn = false;
  let failWrites = false;
  let revision = 0;
  let signOutRequests = 0;
  const records = new Map<string, PersonalRecord>();
  await page.route('**/api/account', (route) => route.fulfill({
    json: { enabled: true, user: signedIn ? { id: 'reader-a', name: 'Reader A', email: 'a@example.test' } : null },
  }));
  await page.route('**/api/personal*', async (route) => {
    expect(route.request().headers()['x-notebook-account']).toBe('reader-a');
    if (route.request().method() === 'GET') {
      await route.fulfill({ json: { records: [...records.values()], nextCursor: null } });
      return;
    }
    if (failWrites) {
      await route.fulfill({ status: 503, json: { error: 'Cloud storage is temporarily unavailable.' } });
      return;
    }
    const body = route.request().postDataJSON();
    const saved = { ...body.record, revision: ++revision, updatedAt: new Date().toISOString() };
    records.set(saved.id, saved);
    await route.fulfill({ json: { record: saved } });
  });
  await page.route('**/api/auth/sign-out', (route) => {
    signedIn = false;
    signOutRequests++;
    return route.fulfill({ json: { success: true } });
  });
  await page.goto('/self/');
  await page.getByRole('button', { name: '+ New page', exact: true }).click();
  await page.getByLabel('Page title', { exact: true }).fill('Browser-only thought');
  await page.getByRole('textbox', { name: 'Document body', exact: true }).fill('This stays in IndexedDB until I choose import.');
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-save-state')).toHaveText('Saved on this device');
  signedIn = true;
  await page.goto('/self/');
  await expect(page.locator('[data-storage-badge]')).toHaveText('SYNCED TO YOUR ACCOUNT');
  await expect(page.locator('#cloud-local-import')).toBeVisible();
  expect(records.size).toBe(0);
  await expect(page.locator('#self-pages')).not.toContainText('Browser-only thought');
  await page.getByRole('button', { name: 'Import browser data into my account', exact: true }).click();
  await expect(page.locator('#cloud-local-import-status')).toContainText('Imported 1 items');
  await expect(page.getByRole('button', { name: 'Browser-only thought', exact: true })).toBeVisible();
  expect(records.size).toBe(1);
  await page.getByRole('button', { name: '+ New page', exact: true }).click();
  await page.getByLabel('Page title', { exact: true }).fill('Cloud-only thought');
  await page.getByRole('textbox', { name: 'Document body', exact: true }).fill('Save this online, not to the guest notebook.');
  await page.getByRole('button', { name: 'Sign out', exact: true }).click();
  await expect(page.locator('#account-feedback')).toContainText('Save or discard');
  expect(signOutRequests).toBe(0);
  failWrites = true;
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-status')).toContainText('Cloud storage is temporarily unavailable');
  await expect(page.locator('#self-save-state')).toHaveText('Unsaved changes');
  expect(records.size).toBe(1);
  failWrites = false;
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-save-state')).toHaveText('Saved to your account');
  expect(records.size).toBe(2);
  await page.getByRole('button', { name: 'Sign out', exact: true }).click();
  await expect(page.locator('[data-storage-badge]')).toHaveText('ON THIS DEVICE');
  await expect(page.getByRole('button', { name: 'Browser-only thought', exact: true })).toBeVisible();
  await expect(page.locator('#self-pages')).not.toContainText('Cloud-only thought');
});

test('a failed account lookup cannot silently select another storage adapter', async ({ page }) => {
  await page.route('**/api/account', (route) => route.fulfill({ status: 503, json: { error: 'Unavailable' } }));
  await page.goto('/self/');
  await expect(page.locator('#self-status')).toContainText('Account status is unavailable');
  await expect(page.getByRole('button', { name: '+ New page', exact: true })).toBeDisabled();
});

test('login rejects external and malformed return destinations', async ({ page }) => {
  await page.route('**/api/account', (route) => route.fulfill({
    json: { enabled: true, user: { id: 'reader-a', name: 'Reader A', email: 'a@example.test' } },
  }));
  await page.route('**/api/personal*', (route) => route.fulfill({ json: { records: [], nextCursor: null } }));
  for (const returnTo of ['https://[', '//outside.example/path', '/\\outside.example/path']) {
    await page.goto(`/login/?returnTo=${encodeURIComponent(returnTo)}`);
    await expect(page).toHaveURL(/\/self\/$/);
    await expect(page.getByRole('button', { name: '+ New page', exact: true })).toBeEnabled();
  }
});
