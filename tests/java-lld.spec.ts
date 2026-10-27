import { existsSync, readFileSync, statSync } from 'node:fs';
import { test, expect } from '@playwright/test';
import { javaLldNotebook } from '../src/data/java-lld';

const lessons = javaLldNotebook.sections.flatMap((section) =>
  section.lessons.map((lesson) => ({ ...lesson, section: section.slug })),
);
const root = new URL('../', import.meta.url);

function explanatoryWords(markdown: string) {
  return markdown
    .replace(/^---\r?\n[\s\S]*?\r?\n---\r?\n/, '')
    .replace(/^```[^\n]*\n[\s\S]*?^```[^\n]*$/gm, '')
    .replace(/^\[\^[^\]]+\]:.*(?:\n[ \t]+.*)*/gm, '')
    .replace(/<\/?[a-z][^<>]*>/gi, '')
    .replace(/\]\([^)]+\)/g, ']')
    .match(/[\p{L}\p{N}]+(?:['’-][\p{L}\p{N}]+)*/gu)?.length ?? 0;
}

test('explanatory counting preserves inequalities but excludes markup and fenced code', () => {
  const markdown = 'Before `0 <= count`.\n\nThis must remain.\n\n`count >= 0` after.\n\n'
    + '<figure class="excluded">Visible caption</figure>\n\n'
    + '```java\nfake hidden tokens\n```\n\n[^ref]: hidden citation words';
  expect(explanatoryWords(markdown)).toBe(11);
});

test('LLD lessons meet the agreed explanatory depth and link real local artifacts', async ({ page }) => {
  await page.goto('/java-lld/');
  const idsByPath = new Map<string, Set<string>>();
  for (const lesson of lessons) {
    const file = new URL(`src/notebooks/java-lld/${lesson.slug}.md`, root);
    expect(existsSync(file), `Unwritten lesson: ${lesson.slug}`).toBe(true);
    const markdown = readFileSync(file, 'utf8');
    const minimum = lesson.section.startsWith('case-studios') ? 2500
      : lesson.tier === 'foundation' ? 900 : lesson.tier === 'deep-dive' ? 1500 : 1200;
    expect(explanatoryWords(markdown), `Explanatory depth: ${lesson.slug}`).toBeGreaterThanOrEqual(minimum);
    expect(markdown, `Unfilled evidence count: ${lesson.slug}`).not.toMatch(/^Evidence:.*\b[A-Z][A-Z_]+_COUNT\b/m);
    expect(markdown, `Missing corresponding figure: ${lesson.slug}`).toContain(`/images/notebooks/java-lld/${lesson.slug}.svg`);
    const html = readFileSync(new URL(`dist/client/java-lld/${lesson.slug}/index.html`, root), 'utf8');
    const inspection = await page.evaluate((source) => {
      const document = new DOMParser().parseFromString(source, 'text/html');
      const article = document.querySelector('.lesson-prose');
      if (!article) throw new Error('Missing lesson content');
      return {
        links: [...article.querySelectorAll('a[href], img[src]')].map((element) => element.getAttribute('href') ?? element.getAttribute('src')!),
        ids: [...document.querySelectorAll('[id]')].map((element) => element.id),
      };
    }, html);
    idsByPath.set(`/java-lld/${lesson.slug}/`, new Set(inspection.ids));
    for (const href of inspection.links) {
      const url = new URL(href, `https://notebook.invalid/java-lld/${lesson.slug}/`);
      if (url.origin !== 'https://notebook.invalid') continue;
      const pathname = decodeURIComponent(url.pathname);
      const filePath = new URL(`dist/client${pathname}`, root);
      const pagePath = new URL(`dist/client${pathname.replace(/\/?$/, '/')}index.html`, root);
      expect.soft((existsSync(filePath) && statSync(filePath).isFile()) || existsSync(pagePath), `Broken local artifact in ${lesson.slug}: ${href}`).toBe(true);
      if (!url.hash || !existsSync(pagePath)) continue;
      const id = decodeURIComponent(url.hash.slice(1));
      if (!idsByPath.has(pathname)) {
        const targetIds = await page.evaluate((source) =>
          [...new DOMParser().parseFromString(source, 'text/html').querySelectorAll('[id]')].map((element) => element.id),
        readFileSync(pagePath, 'utf8'));
        idsByPath.set(pathname, new Set(targetIds));
      }
      expect.soft(idsByPath.get(pathname)!.has(id), `Broken anchor in ${lesson.slug}: ${href}`).toBe(true);
    }
  }
});

test('the LLD path connects resources, runnable examples, private notes and progress', async ({ page, request }) => {
  expect(existsSync(new URL('dist/client/examples/java-lld/target/', root)), 'Generated Maven output must not be published').toBe(false);
  await page.goto('/');
  await page.locator('.course-callout a[href="/java-lld/"]').click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(`${javaLldNotebook.title}.`);
  await expect(page.locator('.curriculum-topic')).toHaveCount(lessons.length);
  await expect(page.getByRole('link', { name: 'Java courses & references' })).toHaveAttribute('href', '/resources/#java');
  await expect(page.getByRole('link', { name: 'Draw and explain your design' })).toHaveAttribute('href', '/whiteboard/');
  const download = await request.get('/examples/java-lld.zip');
  expect(download.status()).toBe(200);
  expect((await download.body()).subarray(0, 4).toString('hex')).toBe('504b0304');
  await page.getByRole('link', { name: 'Start reading', exact: true }).click();
  const title = lessons[0]!.title;
  await page.getByRole('checkbox', { name: `Mark ${title} as read`, exact: true }).check();
  await page.getByRole('navigation', { name: 'Breadcrumb' }).getByRole('link', { name: javaLldNotebook.title, exact: true }).click();
  await expect(page.getByRole('checkbox', { name: `Mark ${title} as read`, exact: true })).toBeChecked();
  await expect(page.locator('[data-progress-text]')).toContainText(`1 / ${lessons.length}`);
  await page.getByRole('button', { name: 'Notes for Orientation and tooling', exact: true }).click();
  const panel = page.getByRole('dialog', { name: 'Notes', exact: true });
  await panel.getByRole('button', { name: '+ New note', exact: true }).click();
  await panel.getByLabel('Note title', { exact: true }).fill('My LLD scope and invariants');
  await panel.getByRole('button', { name: 'Markdown', exact: true }).click();
  await panel.getByRole('textbox', { name: 'Markdown source', exact: true }).fill('The aggregate owns and enforces its invariant.');
  await panel.getByRole('button', { name: 'Save note', exact: true }).click();
  await expect(panel.locator('#note-save-state')).toHaveText('Saved on this device');
  await panel.getByRole('button', { name: 'Close notes', exact: true }).click();
  await page.goto('/self/');
  await page.getByRole('link', { name: 'My LLD scope and invariants', exact: true }).click();
  await expect(panel.getByLabel('Note title', { exact: true })).toHaveValue('My LLD scope and invariants');
});

test('the Java resource track presents specific MOOC and secondary-reading caveats', async ({ page }) => {
  await page.goto('/resources/#java');
  const track = page.locator('#java');
  await expect(track.getByRole('heading', { level: 2 })).toHaveText(javaLldNotebook.title);
  await expect(track.getByRole('link', { name: 'Java Programming MOOC: structured practice' })).toHaveAttribute('href', 'https://java-programming.mooc.fi/');
  await expect(track).toContainText('legacy and unmaintained');
  await expect(track.getByRole('link', { name: 'Java equals() and hashCode() contracts' })).toHaveAttribute('href', 'https://www.baeldung.com/java-equals-hashcode-contracts');
  await expect(track).toContainText('unbounded queues');
  for (const link of await track.locator('.resource-lessons a').all()) {
    expect((await link.innerText()).replace('→', '').trim()).not.toBe('');
    expect(await link.getAttribute('href')).toMatch(/^\/java-lld\/[^/]+\/$/);
  }
});
