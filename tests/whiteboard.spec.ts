import { readFile } from 'node:fs/promises';
import { expect, test, type Page } from '@playwright/test';
import type { BoardRecord, PersonalRecord } from '../src/lib/personal-model';

async function exportBoard(page: Page) {
  const promise = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Export board', exact: true }).click();
  return JSON.parse(await readFile((await (await promise).path())!, 'utf8'));
}

test('native drawings and ordered explanations persist, export, import and appear in Self backups', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));
  await page.goto('/whiteboard/');
  await page.getByRole('button', { name: 'Use request journey', exact: true }).click();
  await expect(page.getByRole('region', { name: 'Excalidraw canvas', exact: true }).locator('canvas').first()).toBeVisible();
  await page.locator('label[title="Rectangle — R or 2"]').click();
  await page.locator('.board-canvas').scrollIntoViewIfNeeded();
  const canvas = (await page.locator('.board-canvas').boundingBox())!;
  await page.mouse.move(canvas.x + canvas.width * .6, canvas.y + canvas.height * .6);
  await page.mouse.down();
  await page.mouse.move(canvas.x + canvas.width * .8, canvas.y + canvas.height * .8, { steps: 8 });
  await page.mouse.up();
  await page.getByLabel('Board title', { exact: true }).fill('Retry boundaries');
  await page.getByLabel('Explain this step', { exact: true }).fill('The client cannot infer commit from a timeout.');
  await page.getByRole('button', { name: 'Save board', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Saved on this device' })).toBeVisible();
  const url = page.url();
  await page.reload();
  await expect(page.getByLabel('Board title', { exact: true })).toHaveValue('Retry boundaries');
  await expect(page.getByLabel('Explain this step', { exact: true })).toHaveValue('The client cannot infer commit from a timeout.');
  await page.getByRole('button', { name: 'Next step →', exact: true }).click();
  await expect(page.getByLabel('Step title', { exact: true })).toHaveValue('02 / Commit before reply');
  const exported = await exportBoard(page);
  expect(exported.pages).toHaveLength(3);
  expect(exported.pages[0].scene.type).toBe('excalidraw');
  expect(exported.pages[0].scene.elements.filter((element: { type: string }) => element.type === 'rectangle')).toHaveLength(4);
  expect(exported.pages[0].scene.elements.some((element: { type: string }) => element.type === 'arrow')).toBe(true);
  await page.getByRole('button', { name: 'Edit JSON', exact: true }).click();
  exported.pages[1].explanation = 'An agent can revise the explanation and preserve the native drawing.';
  await page.getByLabel('Editable board JSON', { exact: true }).fill(JSON.stringify(exported));
  await page.getByRole('button', { name: 'Apply JSON to draft', exact: true }).click();
  await page.getByRole('button', { name: 'Next step →', exact: true }).click();
  await expect(page.getByLabel('Explain this step', { exact: true })).toHaveValue(exported.pages[1].explanation);
  await page.getByRole('button', { name: 'Save board', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Saved on this device' })).toBeVisible();
  await page.goto('/self/');
  await page.getByRole('link', { name: 'Retry boundaries', exact: true }).click();
  await expect(page).toHaveURL(url);
  await expect(page.getByLabel('Board title', { exact: true })).toHaveValue('Retry boundaries');
  const svgPromise = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Export SVG', exact: true }).click();
  const svg = await readFile((await (await svgPromise).path())!, 'utf8');
  expect(svg).toContain('<svg');
  expect(svg).toContain('Client');
  await page.getByLabel('Import board JSON', { exact: true }).setInputFiles({
    name: 'agent-board.engg-board.json', mimeType: 'application/json',
    buffer: Buffer.from(JSON.stringify({ ...exported, title: 'Agent-authored sequence' })),
  });
  await expect(page.getByLabel('Board title', { exact: true })).toHaveValue('Agent-authored sequence');
  await page.getByRole('button', { name: 'Save board', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Saved on this device' })).toBeVisible();
  await page.goto('/self/');
  await page.locator('.self-backups summary').click();
  const backupPromise = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Export all personal data', exact: true }).click();
  const backup = JSON.parse(await readFile((await (await backupPromise).path())!, 'utf8'));
  expect(backup.records.filter((record: PersonalRecord) => record.kind === 'board')).toHaveLength(2);
  expect(errors).toEqual([]);
});

test('cloud boards report failures, preserve edits and reject stale overwrites', async ({ page }) => {
  let saved: BoardRecord | undefined;
  let failWrites = false;
  let conflict = false;
  await page.route('**/api/account', (route) => route.fulfill({ json: { enabled: true, user: { id: 'board-owner', name: 'Architect', email: 'architect@example.test' } } }));
  await page.route('**/api/personal*', async (route) => {
    expect(route.request().headers()['x-notebook-account']).toBe('board-owner');
    if (route.request().method() === 'GET') return route.fulfill({ json: { records: saved ? [saved] : [], nextCursor: null } });
    if (failWrites) return route.fulfill({ status: 503, json: { error: 'Cloud storage is temporarily unavailable.' } });
    if (conflict) return route.fulfill({ status: 409, json: { error: 'Changed elsewhere', code: 'REVISION_CONFLICT' } });
    const { record } = route.request().postDataJSON();
    saved = { ...record, revision: (saved?.revision ?? 0) + 1 };
    return route.fulfill({ json: { record: saved } });
  });
  await page.goto('/whiteboard/');
  await page.getByRole('button', { name: '+ New board', exact: true }).click();
  await page.getByLabel('Board title', { exact: true }).fill('Private architecture');
  failWrites = true;
  await page.getByRole('button', { name: 'Save board', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('temporarily unavailable');
  expect(saved).toBeUndefined();
  await expect(page.getByLabel('Board title', { exact: true })).toHaveValue('Private architecture');
  await page.getByRole('button', { name: 'Sign out', exact: true }).click();
  await expect(page.locator('#account-feedback')).toContainText('Save or discard');
  failWrites = false;
  await page.getByRole('button', { name: 'Save board', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Saved to your account' })).toBeVisible();
  conflict = true;
  await page.getByLabel('Board title', { exact: true }).fill('Unsaved newer design');
  await page.getByRole('button', { name: 'Save board', exact: true }).click();
  await expect(page.locator('.board-desk [role="alert"]')).toContainText('changed in another tab or device');
  await expect(page.getByLabel('Board title', { exact: true })).toHaveValue('Unsaved newer design');
  expect(saved?.title).toBe('Private architecture');
});

test('source errors leave the current draft intact and the workspace fits mobile', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 812 });
  await page.goto('/whiteboard/');
  await page.getByRole('button', { name: 'Use request journey', exact: true }).click();
  await expect(page.locator('.board-canvas canvas').first()).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.getByRole('button', { name: 'Edit JSON', exact: true }).click();
  await page.getByLabel('Editable board JSON', { exact: true }).fill('{"format": "wrong"}');
  await page.getByRole('button', { name: 'Apply JSON to draft', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('existing board was not changed');
  await expect(page.getByLabel('Board title', { exact: true })).toHaveValue('Request, commit, retry');
  await page.getByRole('button', { name: 'Save board', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Apply the edited JSON');
});
