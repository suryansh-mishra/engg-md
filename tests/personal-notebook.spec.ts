import { readFile } from 'node:fs/promises';
import { test, expect, type Page } from '@playwright/test';
import { curriculumLessons } from '../src/data/learning-path';
import { notebookLessons, termGroups } from '../src/data/notebooks';
import { generateKnowledgeGraph, type KnowledgeGraph } from '../scripts/generate-knowledge-graph';

const lessonPath = '/system/learn/follow-one-request/';
const publishedCount = curriculumLessons.length + notebookLessons.length + termGroups.flatMap((group) => group.lessons).length;
const imageUrl = 'https://images.example.test/diagram.svg';
const image = '<svg xmlns="http://www.w3.org/2000/svg" width="80" height="40"><rect width="80" height="40" fill="#ddd"/></svg>';

async function selectPassage(page: Page) {
  return page.locator('[data-reading-root] > p').first().evaluate((paragraph) => {
    const range = document.createRange();
    range.selectNodeContents(paragraph);
    const selection = window.getSelection()!;
    selection.removeAllRanges();
    selection.addRange(range);
    return range.toString();
  });
}
async function highlightCount(page: Page) {
  return page.evaluate(() => typeof Highlight === 'function' && CSS.highlights
    ? CSS.highlights.get('engg-notes')?.size ?? 0 : document.querySelectorAll('mark[data-personal-highlight]').length);
}
async function createPage(page: Page, heading: string, markdown: string) {
  await page.goto('/self/');
  await page.getByRole('button', { name: '+ New page', exact: true }).click();
  await page.getByLabel('Page title', { exact: true }).fill(heading);
  await page.getByRole('button', { name: 'Markdown', exact: true }).click();
  await page.getByRole('textbox', { name: 'Markdown source', exact: true }).fill(markdown);
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-save-state')).toHaveText('Saved on this device');
}

async function exportBackup(page: Page): Promise<string> {
  if (await page.locator('.self-backups').getAttribute('open') === null) await page.locator('.self-backups summary').click();
  const downloadPromise = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Export all personal data', exact: true }).click();
  const download = await downloadPromise;
  return readFile((await download.path())!, 'utf8');
}

test('reading completion persists across curricula, readers, aliases and tabs', async ({ page, context }) => {
  await page.goto(lessonPath);
  const read = page.getByRole('checkbox', { name: 'Mark Follow one request as read', exact: true });
  await expect(read).toBeEnabled();
  await read.check();
  await page.getByRole('navigation', { name: 'Breadcrumb' }).getByRole('link', { name: 'System design', exact: true }).click();
  await expect(page.getByRole('checkbox', { name: 'Mark Follow one request as read', exact: true })).toBeChecked();
  await expect(page.locator('[data-progress-text]')).toContainText(`1 / ${curriculumLessons.length}`);
  await page.goto('/notebook/tcp/');
  await page.getByRole('checkbox', { name: 'Mark TCP as read', exact: true }).check();
  await page.getByRole('link', { name: 'Go deeper into TCP', exact: true }).click();
  await expect(page.getByRole('checkbox', { name: 'Mark TCP as read', exact: true })).toBeChecked();
  const second = await context.newPage();
  await second.goto('/terms/');
  await second.getByRole('checkbox', { name: 'Mark TCP as read', exact: true }).uncheck();
  await expect(page.getByRole('checkbox', { name: 'Mark TCP as read', exact: true })).not.toBeChecked();
});

test('section notes use a rich editor, remote images and persistent contextual links', async ({ page }) => {
  await page.route(imageUrl, (route) => route.fulfill({ contentType: 'image/svg+xml', body: image }));
  await page.goto('/');
  await expect(page.locator('[data-note-resource]')).toHaveCount(0);
  await page.goto('/system/');
  await page.getByRole('button', { name: 'Notes for Request to result', exact: true }).click();
  const panel = page.getByRole('dialog', { name: 'Notes', exact: true });
  await expect(panel).toBeVisible();
  await panel.getByRole('button', { name: '+ New note', exact: true }).click();
  await panel.getByLabel('Note title', { exact: true }).fill('Commit is not a reply');
  await panel.getByRole('button', { name: 'Markdown', exact: true }).click();
  const markdown = `## The boundary\n\n**Commit** and response delivery are different.\n\n![Boundary diagram](${imageUrl})`;
  await panel.getByRole('textbox', { name: 'Markdown source', exact: true }).fill(markdown);
  await panel.getByRole('button', { name: 'Rich text', exact: true }).click();
  await expect(panel.locator('.tiptap strong')).toHaveText('Commit');
  const remoteImage = panel.getByRole('img', { name: 'Boundary diagram' });
  await remoteImage.scrollIntoViewIfNeeded();
  await expect(remoteImage).toHaveJSProperty('naturalWidth', 80);
  await panel.getByRole('button', { name: 'Save note', exact: true }).click();
  await expect(panel.locator('#note-save-state')).toHaveText('Saved on this device');
  await panel.getByRole('button', { name: 'Close notes', exact: true }).click();
  await page.reload();
  await page.getByRole('button', { name: 'Notes for Request to result', exact: true }).click();
  await panel.getByRole('button', { name: 'Edit note: Commit is not a reply', exact: true }).click();
  await expect(panel.locator('.tiptap h2')).toHaveText('The boundary');
  await panel.getByRole('button', { name: 'Close notes', exact: true }).click();
  await page.goto('/self/');
  await page.getByRole('link', { name: 'Commit is not a reply', exact: true }).click();
  await expect(panel).toBeVisible();
  await expect(panel.getByLabel('Note title', { exact: true })).toHaveValue('Commit is not a reply');
});

test('highlights and passage notes persist and re-anchor without altering authored content', async ({ page }) => {
  await page.goto(lessonPath);
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  const passage = await selectPassage(page);
  await page.getByRole('toolbar', { name: 'Selection tools' }).getByRole('button', { name: 'Highlight', exact: true }).click();
  await expect.poll(() => highlightCount(page)).toBeGreaterThan(0);
  await page.reload();
  await expect.poll(() => highlightCount(page)).toBeGreaterThan(0);
  await page.locator('[data-reading-root] > p').first().evaluate((paragraph) => paragraph.prepend('A later editorial introduction. '));
  await page.locator('[data-completion-resource]').check();
  await expect.poll(() => highlightCount(page)).toBeGreaterThan(0);
  expect(await page.evaluate(() => [...CSS.highlights.get('engg-notes')!][0]!.toString())).toBe(passage);
  await selectPassage(page);
  await page.getByRole('toolbar', { name: 'Selection tools' }).getByRole('button', { name: 'Add note', exact: true }).click();
  const panel = page.getByRole('dialog');
  await panel.getByLabel('Note title', { exact: true }).fill('Where does it wait?');
  await panel.getByRole('textbox', { name: 'Note body', exact: true }).fill('Check the database dependency.');
  await panel.getByRole('button', { name: 'Save note', exact: true }).click();
  await expect(panel.locator('#note-save-state')).toHaveText('Saved on this device');
  await page.reload();
  await page.getByRole('button', { name: 'Notes for Follow one request', exact: true }).click();
  await panel.getByRole('button', { name: 'Edit note: Where does it wait?', exact: true }).click();
  await expect(panel.locator('#note-anchor')).toContainText(passage);
  await expect(panel.locator('.tiptap')).toContainText('Check the database dependency.');
  await expect(panel.getByRole('button', { name: 'Find passage', exact: true })).toBeEnabled();
});

test('unplaceable highlights keep the original passage and explicitly report the change', async ({ page }) => {
  await page.goto(lessonPath);
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  const passage = await selectPassage(page);
  await page.getByRole('button', { name: 'Highlight', exact: true }).click();
  await expect.poll(() => highlightCount(page)).toBeGreaterThan(0);
  await page.locator('[data-reading-root] > p').first().evaluate((paragraph) => { paragraph.textContent = 'This paragraph has been rewritten.'; });
  await page.locator('[data-completion-resource]').check();
  await expect(page.locator('#annotation-warning')).toContainText('could not be placed');
  await page.getByRole('button', { name: 'Notes for Follow one request', exact: true }).click();
  await expect(page.locator('#highlights-list blockquote')).toHaveText(passage);
  await expect(page.getByRole('button', { name: 'Find passage', exact: true })).toBeDisabled();
  await page.getByRole('button', { name: 'Remove highlight', exact: true }).click();
  await expect(page.locator('#highlights-list blockquote')).toHaveCount(0);
});

test('text-node highlight fallback preserves structure and can remove annotations', async ({ page }) => {
  await page.addInitScript(() => Object.defineProperty(window, 'Highlight', { value: undefined }));
  await page.goto(lessonPath);
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  const originalLinks = await page.locator('[data-reading-root] a').count();
  await selectPassage(page);
  await page.getByRole('button', { name: 'Highlight', exact: true }).click();
  await expect.poll(() => highlightCount(page)).toBeGreaterThan(0);
  expect(await page.locator('[data-reading-root] a').count()).toBe(originalLinks);
  await page.getByRole('button', { name: 'Notes for Follow one request', exact: true }).click();
  await page.getByRole('button', { name: 'Remove highlight', exact: true }).click();
  await expect(page.locator('mark[data-personal-highlight]')).toHaveCount(0);
});

test('highlighting a passage repeatedly reuses one record and one painted range', async ({ page }) => {
  await page.goto(lessonPath);
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  for (let attempt = 0; attempt < 3; attempt++) {
    await selectPassage(page);
    await page.getByRole('button', { name: 'Highlight', exact: true }).click();
    await expect(page.locator('#personal-feedback')).toContainText(attempt ? 'already highlighted' : 'Highlight saved');
    await expect(page.locator('#saved-annotation-count')).toHaveText('1');
  }
  await page.reload();
  await expect(page.locator('#saved-annotation-count')).toHaveText('1');
  await selectPassage(page);
  await page.getByRole('button', { name: 'Add note', exact: true }).click();
  await page.getByLabel('Note title', { exact: true }).fill('Keep the attached note');
  await page.getByRole('textbox', { name: 'Note body', exact: true }).fill('A separate note, not another painted highlight.');
  await page.getByRole('button', { name: 'Save note', exact: true }).click();
  await expect(page.locator('#note-save-state')).toHaveText('Saved on this device');
  await expect.poll(() => highlightCount(page)).toBe(1);
  await expect(page.locator('#annotation-warning')).toBeHidden();
  await page.getByRole('button', { name: 'Close notes', exact: true }).click();
  await page.goto('/self/');
  const backup = JSON.parse(await exportBackup(page));
  expect(backup.records.filter((record: { kind: string }) => record.kind === 'highlight')).toHaveLength(1);
  expect(backup.records.filter((record: { kind: string }) => record.kind === 'note')).toHaveLength(1);
});

test('concurrent imports reuse a highlight but retain identical text at other locations', async ({ page, context }) => {
  await page.goto(lessonPath);
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  await selectPassage(page);
  await page.getByRole('button', { name: 'Highlight', exact: true }).click();
  await expect(page.locator('#saved-annotation-count')).toHaveText('1');
  await page.goto('/self/');
  const backup = JSON.parse(await exportBackup(page));
  const original = backup.records[0];
  await page.goto(lessonPath);
  await page.getByRole('button', { name: 'Notes for Follow one request', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Remove highlight', exact: true }).click();
  await expect.poll(() => highlightCount(page)).toBe(0);
  await page.goto('/self/');
  const second = await context.newPage();
  await second.goto('/self/');
  for (const tab of [page, second]) {
    await expect(tab.getByRole('button', { name: '+ New page', exact: true })).toBeEnabled();
    await tab.locator('.self-backups summary').click();
  }
  const payload = (records: unknown[]) => ({ name: 'backup.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify({ ...backup, records })) });
  await Promise.all([
    page.locator('#self-restore').setInputFiles(payload([{ ...original, id: 'highlight:first-tab' }])),
    second.locator('#self-restore').setInputFiles(payload([{ ...original, id: 'highlight:second-tab' }])),
  ]);
  await expect(page.locator('#self-status')).toContainText('Imported');
  await expect(second.locator('#self-status')).toContainText('Imported');
  expect(JSON.parse(await exportBackup(page)).records).toHaveLength(1);
  await page.locator('#self-restore').setInputFiles(payload([
    { ...original, id: 'highlight:another-position', anchor: { ...original.anchor, start: original.anchor.start + 1000, end: original.anchor.end + 1000 } },
    { ...original, id: 'highlight:another-reader', resource: '/terms/tcp/' },
  ]));
  await expect(page.locator('#self-status')).toContainText('Imported 2 items');
  expect(JSON.parse(await exportBackup(page)).records).toHaveLength(3);
});

test('upgrading existing storage merges duplicate highlights without losing notes or revision history', async ({ page }) => {
  await page.goto('/');
  await page.evaluate(() => new Promise<void>((resolve, reject) => {
    const request = indexedDB.open('engg-md-personal', 2);
    request.onupgradeneeded = () => request.result.createObjectStore('records', { keyPath: 'id' });
    request.onerror = () => reject(request.error);
    request.onsuccess = () => {
      const transaction = request.result.transaction('records', 'readwrite');
      const store = transaction.objectStore('records');
      const exact = 'The same passage';
      const anchor = { exact, prefix: 'Before', suffix: 'After', start: 10, end: 10 + exact.length };
      const base = { resource: '/system/learn/follow-one-request/', anchor, updatedAt: new Date().toISOString() };
      store.put({ ...base, id: 'highlight:a', kind: 'highlight', revision: 2 });
      store.put({ ...base, id: 'highlight:b', kind: 'highlight', revision: 80 });
      store.put({ ...base, id: 'note:a', kind: 'note', title: 'First attached note', markdown: 'Keep first.', revision: 3 });
      store.put({ ...base, id: 'note:b', kind: 'note', title: 'Second attached note', markdown: 'Keep second.', revision: 4 });
      transaction.oncomplete = () => { request.result.close(); resolve(); };
      transaction.onerror = () => reject(transaction.error);
    };
  }));
  await createPage(page, 'After upgrade', 'The revision counter must not move backwards.');
  const backup = JSON.parse(await exportBackup(page));
  expect(backup.records.filter((record: { kind: string }) => record.kind === 'highlight')).toHaveLength(1);
  expect(backup.records.filter((record: { kind: string }) => record.kind === 'note')).toHaveLength(2);
  expect(backup.records.find((record: { kind: string }) => record.kind === 'document').revision).toBeGreaterThan(80);
  await page.reload();
  await expect(page.locator('#self-reading-notes a')).toHaveCount(3);
});

test('saved highlights are reachable from Self and can be opened by clicking the passage', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.goto(lessonPath);
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  const passage = await selectPassage(page);
  await page.getByRole('button', { name: 'Highlight', exact: true }).click();
  const index = page.locator('#saved-annotations');
  await expect(index).toBeVisible();
  await expect(page.locator('#saved-annotation-count')).toHaveText('1');
  await index.locator('summary').click();
  await expect(index.getByRole('link')).toHaveText(passage);
  await index.getByRole('button', { name: 'Read passage', exact: true }).click();
  await expect(page.locator('.annotation-target')).toBeVisible();
  await page.goto('/self/');
  const link = page.locator('#self-reading-notes a').first();
  await expect(link).toHaveAttribute('href', /\?annotation=highlight%3A/);
  await link.click();
  const panel = page.getByRole('dialog');
  await expect(panel).toBeVisible();
  await expect(panel.locator('.highlight-entry')).toBeFocused();
  await panel.getByRole('button', { name: 'Find passage', exact: true }).click();
  const point = await page.locator('[data-reading-root] > p').first().evaluate((paragraph) => {
    const walker = document.createTreeWalker(paragraph, NodeFilter.SHOW_TEXT);
    while (walker.nextNode()) {
      const node = walker.currentNode;
      if ((node.textContent?.trim().length ?? 0) < 5 || node.parentElement?.closest('a')) continue;
      const range = document.createRange();
      range.setStart(node, 1);
      range.setEnd(node, 3);
      const rect = range.getBoundingClientRect();
      return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
    }
    throw new Error('No clickable passage text.');
  });
  await page.mouse.click(point.x, point.y);
  await expect(panel).toBeVisible();
  await panel.getByRole('button', { name: 'Remove highlight', exact: true }).click();
  await expect.poll(() => highlightCount(page)).toBe(0);
  await panel.getByRole('button', { name: 'Close notes', exact: true }).click();
  await expect(index).toBeHidden();
  await page.reload();
  await expect.poll(() => highlightCount(page)).toBe(0);
});

test('attached notes can jump to and detach their highlight without deleting the note', async ({ page }) => {
  await page.goto(lessonPath);
  await expect(page.locator('[data-completion-resource]')).toBeEnabled();
  await selectPassage(page);
  await page.getByRole('button', { name: 'Add note', exact: true }).click();
  const panel = page.getByRole('dialog');
  await panel.getByLabel('Note title', { exact: true }).fill('A durable thought');
  await panel.getByRole('textbox', { name: 'Note body', exact: true }).fill('Keep the note after detaching.');
  await panel.getByRole('button', { name: 'Save note', exact: true }).click();
  await expect(panel.locator('#note-save-state')).toHaveText('Saved on this device');
  await panel.getByRole('button', { name: 'Go to attached passage', exact: true }).click();
  await expect(panel).not.toBeVisible();
  await expect(page.locator('.annotation-target')).toBeVisible();
  await page.getByRole('button', { name: 'Notes for Follow one request', exact: true }).click();
  await panel.getByRole('button', { name: 'Edit note: A durable thought', exact: true }).click();
  await panel.getByRole('textbox', { name: 'Note body', exact: true }).fill('Keep the note and these newer edits after detaching.');
  await panel.getByRole('button', { name: 'Detach highlight', exact: true }).click();
  await expect(panel.locator('#note-anchor')).toBeHidden();
  await expect(panel.locator('#note-save-state')).toHaveText('Unsaved changes');
  await expect(panel.locator('.tiptap')).toHaveText('Keep the note and these newer edits after detaching.');
  await expect.poll(() => highlightCount(page)).toBe(0);
  await panel.getByRole('button', { name: 'Save note', exact: true }).click();
  await expect(panel.locator('#note-save-state')).toHaveText('Saved on this device');
  await page.reload();
  await page.getByRole('button', { name: 'Notes for Follow one request', exact: true }).click();
  await panel.getByRole('button', { name: 'Edit note: A durable thought', exact: true }).click();
  await expect(panel.locator('.tiptap')).toHaveText('Keep the note and these newer edits after detaching.');
  await expect(panel.locator('#note-anchor')).toBeHidden();
});

test('desktop completion controls are compact and padded on the right', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 1000 });
  for (const path of ['/system/', '/os/', '/system/reading/', '/terms/']) {
    await page.goto(path);
    const row = page.locator('.lesson-list > li:has(> .completion-control)').first();
    const rowBox = (await row.boundingBox())!;
    const checkboxBox = (await row.locator('input').boundingBox())!;
    const linkBox = (await row.locator('a').first().boundingBox())!;
    expect(checkboxBox.width).toBeLessThanOrEqual(14);
    expect(checkboxBox.x).toBeGreaterThan(linkBox.x + linkBox.width);
    expect(rowBox.x + rowBox.width - checkboxBox.x - checkboxBox.width).toBeGreaterThanOrEqual(10);
  }
  await page.goto('/system/');
  await expect(page.locator('.curriculum-provenance')).toHaveCount(0);
  await page.goto('/os/');
  expect(await page.locator('.source-note').evaluate((element) => getComputedStyle(element).borderTopWidth)).toBe('0px');
});

test('Markdown mode has no inactive formatting toolbar or overlapping footer outline', async ({ page }) => {
  await createPage(page, 'Editor spacing', 'A readable Markdown field.');
  const source = page.getByRole('textbox', { name: 'Markdown source', exact: true });
  await source.focus();
  await expect(page.getByRole('toolbar', { name: 'Text formatting' })).toBeHidden();
  expect(await source.evaluate((element) => getComputedStyle(element).outlineStyle)).toBe('none');
  expect(await page.locator('.editor-message').evaluate((element) => parseFloat(getComputedStyle(element).paddingTop))).toBeGreaterThanOrEqual(12);
  const sourceBox = (await source.boundingBox())!;
  const footerBox = (await page.locator('.editor-message').boundingBox())!;
  expect(footerBox.y).toBeGreaterThanOrEqual(sourceBox.y + sourceBox.height);
});

test('book references link to online chapters or explain how to locate the cited passage', async ({ page }) => {
  await page.goto(lessonPath);
  const access = page.locator('.book-reference-access');
  await expect(access.first()).toBeVisible();
  await expect(access.getByRole('link', { name: 'Read chapter 1 online ↗', exact: true })).toHaveAttribute('href', 'https://learning.oreilly.com/library/view/database-internals/9781492040330/ch01.html');
  await page.goto('/system/learn/timeouts-and-unknown-outcomes/');
  await expect(access.filter({ hasText: 'Read chapter 9 online' }).getByRole('link')).toHaveAttribute('href', 'https://learning.oreilly.com/library/view/designing-data-intensive-applications/9781098119058/ch09.html');
  await page.goto('/terms/cache/');
  await expect(access.filter({ hasText: 'Author & editions' }).first()).toContainText('cited chapter, section and page range');
  await expect(page.locator('.term-deep-dive .book-reference-access')).toHaveCount(1);
});

test('Self preserves Markdown, renders tables and images, and isolates undo between pages', async ({ page }) => {
  await page.route(imageUrl, (route) => route.fulfill({ contentType: 'image/svg+xml', body: image }));
  const markdown = `## Queue budget\n\n**Bound concurrency.**\n\n| Limit | Value |\n| --- | --- |\n| Pool | 8 |\n\n\`\`\`python\nprint("bounded")\n\`\`\`\n\n![Queue](${imageUrl})`;
  await createPage(page, 'Queue budget', markdown);
  const url = page.url();
  await page.reload();
  await expect(page.getByLabel('Page title', { exact: true })).toHaveValue('Queue budget');
  await expect(page.locator('.tiptap table')).toHaveCount(1);
  const remoteImage = page.getByRole('img', { name: 'Queue', exact: true });
  await remoteImage.scrollIntoViewIfNeeded();
  await expect(remoteImage).toHaveJSProperty('naturalWidth', 80);
  await page.getByRole('button', { name: 'Markdown', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Markdown source', exact: true })).toHaveValue(markdown);
  await page.getByRole('button', { name: '+ New page', exact: true }).click();
  await page.getByLabel('Page title', { exact: true }).fill('A separate page');
  await page.getByRole('textbox', { name: 'Markdown source', exact: true }).fill('No shared undo history.');
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-save-state')).toHaveText('Saved on this device');
  await page.getByRole('button', { name: 'Rich text', exact: true }).click();
  await page.getByRole('button', { name: 'Undo', exact: true }).click();
  await expect(page.locator('.tiptap')).not.toContainText('Queue budget');
  await page.goto(url);
  await expect(page.getByLabel('Page title', { exact: true })).toHaveValue('Queue budget');
});

test('rich editor blocks active markup and unsafe image URLs while retaining source', async ({ page }) => {
  const markdown = '# Unsafe input\n\n[bad](javascript:alert(1))\n\n<img src="x" onerror="document.documentElement.dataset.attacked=\'yes\'">\n\n<script>document.documentElement.dataset.attacked="yes"</script>';
  await createPage(page, 'Safety fixture', markdown);
  await page.reload();
  await expect(page.getByLabel('Page title', { exact: true })).toHaveValue('Safety fixture');
  await expect(page.locator('.tiptap [onerror], .tiptap script, .tiptap a[href^="javascript:"]')).toHaveCount(0);
  expect(await page.locator('html').getAttribute('data-attacked')).toBeNull();
  await page.getByRole('button', { name: 'Add image', exact: true }).click();
  await page.getByRole('textbox', { name: 'URL', exact: true }).fill('data:image/svg+xml,<svg/>');
  await page.getByRole('button', { name: 'Insert', exact: true }).click();
  await expect(page.locator('.editor-message')).toContainText('HTTPS');
  await page.getByRole('button', { name: 'Markdown', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Markdown source', exact: true })).toHaveValue(markdown);
});

test('the image toolbar embeds HTTPS images and persists them as Markdown', async ({ page }) => {
  await page.route(imageUrl, (route) => route.fulfill({ contentType: 'image/svg+xml', body: image }));
  await createPage(page, 'Visual explanation', 'A small diagram follows.');
  await page.getByRole('button', { name: 'Rich text', exact: true }).click();
  await page.getByRole('button', { name: 'Add image', exact: true }).click();
  await page.getByRole('textbox', { name: 'URL', exact: true }).fill(imageUrl);
  await page.getByRole('textbox', { name: 'Image description', exact: true }).fill('A small example');
  await page.getByRole('button', { name: 'Insert', exact: true }).click();
  const remoteImage = page.getByRole('img', { name: 'A small example', exact: true });
  await remoteImage.scrollIntoViewIfNeeded();
  await expect(remoteImage).toHaveJSProperty('naturalWidth', 80);
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-save-state')).toHaveText('Saved on this device');
  await page.reload();
  await expect(page.getByRole('img', { name: 'A small example', exact: true })).toHaveAttribute('src', imageUrl);
  await page.getByRole('button', { name: 'Markdown', exact: true }).click();
  await expect(page.getByRole('textbox', { name: 'Markdown source', exact: true })).toHaveValue(new RegExp(`!\\[A small example\\]\\(https://images\\.example\\.test/diagram\\.svg\\)`));
});

test('concurrent edits fail explicitly instead of overwriting another tab', async ({ page, context }) => {
  await createPage(page, 'Concurrent page', 'Original');
  const second = await context.newPage();
  await second.goto(page.url());
  await expect(second.getByLabel('Page title', { exact: true })).toHaveValue('Concurrent page');
  await second.getByRole('button', { name: 'Markdown', exact: true }).click();
  await second.getByRole('textbox', { name: 'Markdown source', exact: true }).fill('Saved by the other tab');
  await second.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(second.locator('#self-save-state')).toHaveText('Saved on this device');
  await page.getByRole('textbox', { name: 'Markdown source', exact: true }).fill('My unsaved version');
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-status')).toContainText('changed in another tab');
  await expect(page.getByRole('textbox', { name: 'Markdown source', exact: true })).toHaveValue('My unsaved version');
  await second.reload();
  await expect(second.locator('.tiptap')).toHaveText('Saved by the other tab');
});

test('older browser data upgrades without loss and restoration cannot admit a stale writer', async ({ page, context }) => {
  await page.goto('/');
  await page.evaluate(() => new Promise<void>((resolve, reject) => {
    const request = indexedDB.open('engg-md-personal', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('records', { keyPath: 'id' });
    request.onerror = () => reject(request.error);
    request.onsuccess = () => {
      const transaction = request.result.transaction('records', 'readwrite');
      transaction.objectStore('records').put({
        id: 'document:legacy', kind: 'document', resource: '/self/', revision: 1,
        updatedAt: new Date().toISOString(), title: 'Restored page', markdown: 'The original version',
      });
      transaction.oncomplete = () => { request.result.close(); resolve(); };
      transaction.onerror = () => reject(transaction.error);
    };
  }));
  await page.goto('/self/#document%3Alegacy');
  await expect(page.getByLabel('Page title', { exact: true })).toHaveValue('Restored page');
  await page.getByRole('button', { name: 'Markdown', exact: true }).click();
  const backup = await exportBackup(page);
  const second = await context.newPage();
  await second.goto(page.url());
  await expect(second.getByLabel('Page title', { exact: true })).toHaveValue('Restored page');
  second.once('dialog', (dialog) => dialog.accept());
  await second.getByRole('button', { name: 'Delete page', exact: true }).click();
  await expect(second.locator('#self-status')).toHaveText('Page deleted.');
  await second.locator('.self-backups summary').click();
  await second.locator('#self-restore').setInputFiles({ name: 'backup.json', mimeType: 'application/json', buffer: Buffer.from(backup) });
  await expect(second.locator('#self-status')).toContainText('Imported 1 item');
  await page.getByRole('textbox', { name: 'Markdown source', exact: true }).fill('Stale edits after restoration');
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-status')).toContainText('changed in another tab');
  await second.getByRole('button', { name: 'Restored page', exact: true }).click();
  await expect(second.locator('.tiptap')).toHaveText('The original version');
});

test('storage read and write failures are visible and do not pretend to save', async ({ page }) => {
  await page.addInitScript(() => {
    IDBObjectStore.prototype.put = () => { throw new DOMException('Test quota exhausted', 'QuotaExceededError'); };
  });
  await page.goto('/self/');
  await page.getByRole('button', { name: '+ New page', exact: true }).click();
  await page.getByLabel('Page title', { exact: true }).fill('Keep this draft');
  await page.getByRole('textbox', { name: 'Document body', exact: true }).fill('Still in the editor.');
  await page.getByRole('button', { name: 'Save page', exact: true }).click();
  await expect(page.locator('#self-status')).toContainText('Test quota exhausted');
  await expect(page.locator('#self-save-state')).toHaveText('Unsaved changes');
  await expect(page.getByRole('textbox', { name: 'Document body', exact: true })).toHaveText('Still in the editor.');
});

test('unavailable browser storage leaves reading controls disabled with an explicit error', async ({ page }) => {
  await page.addInitScript(() => {
    indexedDB.open = () => { throw new DOMException('Personal storage is blocked', 'SecurityError'); };
  });
  await page.goto(lessonPath);
  await expect(page.locator('#personal-feedback')).toContainText('Personal storage is blocked');
  await expect(page.locator('[data-completion-resource]')).toBeDisabled();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Follow one request');
});

test('portable backups restore notes, highlights, completion and writing without overwriting existing IDs', async ({ page, browser }) => {
  await page.goto(lessonPath);
  await page.locator('[data-completion-resource]').check();
  await selectPassage(page);
  await page.getByRole('button', { name: 'Highlight', exact: true }).click();
  await expect.poll(() => highlightCount(page)).toBeGreaterThan(0);
  await page.getByRole('button', { name: 'Notes for Follow one request', exact: true }).click();
  await page.getByRole('button', { name: '+ New note', exact: true }).click();
  await page.getByLabel('Note title', { exact: true }).fill('Portable note');
  await page.getByRole('textbox', { name: 'Note body', exact: true }).fill('A reading note.');
  await page.getByRole('button', { name: 'Save note', exact: true }).click();
  await expect(page.locator('#note-save-state')).toHaveText('Saved on this device');
  await page.getByRole('button', { name: 'Close notes', exact: true }).click();
  await createPage(page, 'Portable page', 'A portable idea.');
  const backup = await exportBackup(page);
  expect(JSON.parse(backup).records.map((record: { kind: string }) => record.kind).sort()).toEqual(['completion', 'document', 'highlight', 'note']);
  const context = await browser.newContext({ baseURL: 'http://127.0.0.1:4322' });
  const restored = await context.newPage();
  await restored.goto('/self/');
  await expect(restored.getByRole('button', { name: '+ New page', exact: true })).toBeEnabled();
  await restored.locator('.self-backups summary').click();
  const payload = { name: 'backup.json', mimeType: 'application/json', buffer: Buffer.from(backup) };
  await restored.locator('#self-restore').setInputFiles(payload);
  await expect(restored.locator('#self-status')).toContainText('Imported 4 items');
  await restored.locator('#self-restore').setInputFiles(payload);
  await expect(restored.locator('#self-status')).toContainText('4 existing items were left unchanged');
  await expect(restored.getByRole('button', { name: 'Portable page', exact: true })).toBeVisible();
  await expect(restored.getByRole('link', { name: 'Portable note', exact: true })).toBeVisible();
  await restored.goto(lessonPath);
  await expect(restored.locator('[data-completion-resource]')).toBeChecked();
  await expect.poll(() => highlightCount(restored)).toBeGreaterThan(0);
  await context.close();
});

test('graph generation canonicalizes aliases and distinguishes links from term mentions', () => {
  const graph = generateKnowledgeGraph([
    { id: '/lesson/', url: '/lesson/', title: 'A lesson', group: 'Core', kind: 'lesson', description: '', markdown: '[TCP](/notebook/tcp/) and a mutex. `kernel` is code.\n\n[also][ref]\n\n[ref]: /terms/tcp/' },
    { id: '/terms/tcp/', url: '/terms/tcp/', title: 'TCP', group: 'Terms', kind: 'term', description: '', markdown: '', aliases: ['/notebook/tcp/'] },
    { id: '/terms/mutex/', url: '/terms/mutex/', title: 'Mutex', group: 'Terms', kind: 'term', description: '', markdown: '' },
    { id: '/terms/kernel/', url: '/terms/kernel/', title: 'Kernel', group: 'Terms', kind: 'term', description: '', markdown: '' },
  ]);
  expect(graph.links).toEqual([
    { source: '/lesson/', target: '/terms/mutex/', kind: 'term' },
    { source: '/lesson/', target: '/terms/tcp/', kind: 'link' },
  ]);
});

test('the generated public graph covers authored pages, connects canonical terms and never includes private writing', async ({ page }) => {
  const response = await page.request.get('/knowledge-graph.json');
  expect(response.ok()).toBe(true);
  const graph: KnowledgeGraph = await response.json();
  expect(graph.nodes).toHaveLength(publishedCount);
  const ids = new Set(graph.nodes.map((node) => node.id));
  expect(ids.size).toBe(publishedCount);
  expect(graph.nodes.some((node) => node.id.startsWith('/notebook/'))).toBe(false);
  for (const edge of graph.links) {
    expect(ids.has(edge.source)).toBe(true);
    expect(ids.has(edge.target)).toBe(true);
  }
  expect(graph.links).toContainEqual({ source: lessonPath, target: '/terms/tcp/', kind: 'link' });
  await page.goto('/graph/?focus=%2Fterms%2Ftcp%2F');
  await expect(page.locator('#graph-canvas')).toHaveAttribute('data-ready', 'true');
  await expect(page.locator('#graph-selection-heading')).toHaveText('TCP');
  await expect(page.locator('#graph-open')).toHaveAttribute('href', '/terms/tcp/');
  await expect(page.locator('#graph-neighbors a[href="' + lessonPath + '"]')).toHaveCount(1);
  await page.locator('#graph-open').click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('TCP');
  await expect(page.locator('.connections a[href="' + lessonPath + '"]')).toHaveCount(1);
});

test('private writing joins the graph only on the client and filters are reversible', async ({ page }) => {
  await createPage(page, 'My private graph page', `[Request](${lessonPath}) and TCP.`);
  await page.goto('/graph/');
  await expect(page.locator('#graph-canvas')).toHaveAttribute('data-ready', 'true');
  await expect(page.locator('#graph-list a').filter({ hasText: 'My private graph page' })).toHaveCount(1);
  const publicText = await (await page.request.get('/knowledge-graph.json')).text();
  expect(publicText).not.toContain('My private graph page');
  await page.getByLabel('Include my writing', { exact: true }).uncheck();
  await expect(page.locator('#graph-list a').filter({ hasText: 'My private graph page' })).toHaveCount(0);
  await page.getByLabel('Collection', { exact: true }).selectOption('Terms');
  await page.getByRole('searchbox', { name: 'Find a concept', exact: true }).fill('TCP');
  await expect(page.locator('#graph-list a[href="/terms/tcp/"]')).toHaveCount(1);
  await page.getByRole('button', { name: 'Show all', exact: true }).click();
  await expect(page.locator('#graph-list a')).toHaveCount(publishedCount);
});

test('the graph directory and backlinks remain navigable without JavaScript', async ({ browser }) => {
  const context = await browser.newContext({ javaScriptEnabled: false, baseURL: 'http://127.0.0.1:4322' });
  const page = await context.newPage();
  await page.goto('/graph/');
  await expect(page.locator('#graph-list a')).toHaveCount(publishedCount);
  await page.locator('#graph-list a[href="/terms/tcp/"]').click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('TCP');
  const backlink = page.locator('.connections a[href="' + lessonPath + '"]');
  if (!await backlink.isVisible()) await backlink.locator('xpath=ancestor::details[1]/summary').click();
  await backlink.click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Follow one request');
  await context.close();
});

for (const width of [320, 375, 768, 1440]) {
  test(`personal writing, notes, graph and reading controls fit ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    for (const path of ['/', '/system/', '/terms/', '/graph/', '/self/', lessonPath, '/terms/tcp/']) {
      await page.goto(path);
      if (path === '/graph/') {
        await expect(page.locator('#graph-canvas')).toHaveAttribute('data-ready', 'true');
        expect((await page.getByRole('combobox', { name: 'Collection', exact: true }).boundingBox())!.width).toBeGreaterThan(100);
      }
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), path).toBe(true);
    }
    await page.getByRole('button', { name: 'Notes for TCP', exact: true }).click();
    await page.getByRole('button', { name: '+ New note', exact: true }).click();
    expect(await page.getByRole('dialog').evaluate((node) => node.scrollWidth <= node.clientWidth + 1)).toBe(true);
  });
}
