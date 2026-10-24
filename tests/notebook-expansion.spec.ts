import { existsSync, readdirSync } from 'node:fs';
import { test, expect } from '@playwright/test';
import { notebookLessons, notebooks, termGroups } from '../src/data/notebooks';

const authoredLessons = notebookLessons.filter((lesson) =>
  existsSync(new URL(`../src/notebooks/${lesson.notebook.slug}/${lesson.slug}.md`, import.meta.url)),
);
const terms = termGroups.flatMap((group) => group.lessons);
const authoredTerms = terms.filter((term) =>
  existsSync(new URL(`../src/notebook/${term.slug}.md`, import.meta.url)),
);

test('expansion manifests, authored sources, and built routes agree', async () => {
  expect(notebookLessons.filter((lesson) => !authoredLessons.includes(lesson)), 'Missing canonical expansion lessons').toEqual([]);
  expect(terms.filter((term) => !authoredTerms.includes(term)), 'Missing canonical term refreshers').toEqual([]);
  expect(new Set(notebookLessons.map((lesson) => lesson.path)).size).toBe(notebookLessons.length);
  expect(new Set(terms.map((term) => term.slug)).size).toBe(terms.length);
  for (const notebook of notebooks) {
    expect(new Set(notebook.sections.map((section) => section.slug)).size).toBe(notebook.sections.length);
    const directory = new URL(`../src/notebooks/${notebook.slug}/`, import.meta.url);
    const canonical = new Set(notebookLessons.filter((lesson) => lesson.notebook.slug === notebook.slug).map((lesson) => `${lesson.slug}.md`));
    if (existsSync(directory)) {
      for (const filename of readdirSync(directory).filter((name) => name.endsWith('.md'))) {
        expect(canonical.has(filename), `Unlisted ${notebook.slug} source: ${filename}`).toBe(true);
      }
    }
    expect(existsSync(new URL(`../dist/client${notebook.path}index.html`, import.meta.url))).toBe(true);
  }
  for (const lesson of authoredLessons) {
    expect(existsSync(new URL(`../dist/client${lesson.path}index.html`, import.meta.url)), `Missing built lesson: ${lesson.path}`).toBe(true);
  }
  for (const term of authoredTerms) {
    expect(existsSync(new URL(`../dist/client/terms/${term.slug}/index.html`, import.meta.url)), `Missing built term: ${term.slug}`).toBe(true);
  }
});

for (const term of authoredTerms) {
  test(`term/${term.slug}: a short cited reference`, async ({ page }) => {
    await page.goto(`/terms/${term.slug}/`);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(term.title);
    const article = page.locator('.notebook-prose');
    await expect(article.locator('> p')).toHaveCount(1);
    expect(await article.locator('a[data-footnote-ref]').count()).toBeGreaterThan(0);
    expect(await article.locator('.footnotes ol > li').count()).toBeGreaterThan(0);
    for (const link of await article.locator('a[data-footnote-ref]').all()) {
      const hash = (await link.getAttribute('href'))!;
      expect(await page.evaluate((value) => !!document.getElementById(value.slice(1)), hash)).toBe(true);
    }
  });
}

for (const notebook of notebooks) {
  test(`${notebook.slug}: curriculum links only authored lessons and retains original sources`, async ({ page }) => {
    await page.goto(notebook.path);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(`${notebook.title}.`);
    await expect(page.locator('.module-detail')).toHaveCount(notebook.sections.length);
    await expect(page.locator('.curriculum-topic')).toHaveCount(notebook.sections.reduce((count, section) => count + section.lessons.length, 0));
    const authored = authoredLessons.filter((lesson) => lesson.notebook.slug === notebook.slug);
    await expect(page.locator('.topic-title a')).toHaveCount(authored.length);
    const originals = notebook.sections.flatMap((section) => section.lessons).filter((lesson) => lesson.primaryUrl);
    expect(await page.locator('a.original-source').evaluateAll((links) => links.map((link) => link.getAttribute('href')))).toEqual(originals.map((lesson) => lesson.primaryUrl));
    const lastSection = notebook.sections.at(-1)!;
    await page.goto(`${notebook.path}#${lastSection.slug}`);
    await expect(page.locator(`#${lastSection.slug}`)).toHaveAttribute('open', '');
  });
}

test('reading stays inside system design and core curriculum stays separate', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('link', { name: 'Explore curriculum', exact: true })).toHaveAttribute('href', '/system/');
  await expect(page.locator('a[href="/system/reading/"]')).toHaveCount(0);
  for (const notebook of notebooks.filter((entry) => entry.slug !== 'engg-reading')) {
    await expect(page.locator(`.course-callout a[href="${notebook.path}"]`)).toHaveCount(1);
  }
  await page.goto('/system/');
  await expect(page.getByRole('navigation', { name: 'System design volumes' }).getByRole('link', { name: 'Engg Reading' })).toHaveAttribute('href', '/system/reading/');
  await expect(page.locator('.module-detail')).toHaveCount(16);
  await expect(page.locator('.module-detail .lesson-list li')).toHaveCount(155);
});

test('term index links existing references and canonical protocol aliases share the lesson', async ({ page }) => {
  await page.goto('/terms/');
  await expect(page.locator('.term-group .lesson-list li')).toHaveCount(28);
  await expect(page.locator('.term-title-link')).toHaveCount(authoredTerms.length);
  await expect(page.locator('.term-depth-link')).toHaveCount(terms.length);
  for (const slug of ['tcp', 'tls', 'http', 'dns']) {
    await page.goto(`/terms/${slug}/`);
    const canonical = await page.locator('.notebook-prose').innerHTML();
    await expect(page.locator('.notebook-prose > p')).toHaveCount(1);
    await page.goto(`/notebook/${slug}/`);
    expect(await page.locator('.notebook-prose').innerHTML()).toBe(canonical);
  }
});

for (const notebook of notebooks) {
  const lesson = authoredLessons.find((entry) => entry.notebook.slug === notebook.slug);
  if (!lesson) continue;
  test(`${notebook.slug}: reader navigation never leaves its collection`, async ({ page }) => {
    await page.goto(lesson.path);
    const collectionPaths = new Set(authoredLessons.filter((entry) => entry.notebook.slug === notebook.slug).map((entry) => entry.path));
    for (const link of await page.locator('.section-reading-nav a, .section-pagination a[rel]').all()) {
      expect(collectionPaths.has((await link.getAttribute('href'))!)).toBe(true);
    }
    await expect(page.locator('.section-reading-nav a[aria-current="page"]')).toHaveAttribute('href', lesson.path);
    for (const link of await page.getByRole('navigation', { name: 'On this page' }).getByRole('link').all()) {
      const hash = (await link.getAttribute('href'))!;
      expect(await page.evaluate((value) => !!document.getElementById(value.slice(1)), hash)).toBe(true);
    }
  });
}

for (const width of [375, 768, 1440]) {
  test(`expanded curricula and readers fit a ${width}px viewport`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    const paths = ['/', '/terms/', ...notebooks.map((notebook) => notebook.path), ...notebooks.flatMap((notebook) => {
      const lesson = authoredLessons.find((entry) => entry.notebook.slug === notebook.slug);
      return lesson ? [lesson.path] : [];
    })];
    for (const path of paths) {
      await page.goto(path);
      await page.locator('details.module-detail').evaluateAll((details) => details.forEach((detail) => detail.setAttribute('open', '')));
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1), `Horizontal overflow: ${path}`).toBe(true);
    }
  });
}
