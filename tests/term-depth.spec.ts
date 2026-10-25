import { existsSync, readdirSync } from 'node:fs';
import { test, expect } from '@playwright/test';
import { termGroups } from '../src/data/notebooks';

const terms = termGroups.flatMap((group) => group.lessons);

test('every reference has a canonical deep dive, diagram and runnable example', () => {
  const directory = new URL('../src/term-deep-dives/', import.meta.url);
  expect(readdirSync(directory).filter((name) => name.endsWith('.md')).sort())
    .toEqual(terms.map((term) => `${term.slug}.md`).sort());
  for (const term of terms) {
    expect(existsSync(new URL(`../public/images/terms/${term.slug}.svg`, import.meta.url))).toBe(true);
    expect(['py', 'c'].some((extension) =>
      existsSync(new URL(`../public/examples/terms/${term.slug}.${extension}`, import.meta.url)),
    ), `Missing runnable example: ${term.slug}`).toBe(true);
  }
});

for (const term of terms) {
  test(`${term.slug}: definition and deep dive keep distinct, resolvable references`, async ({ page }) => {
    await page.goto(`/terms/${term.slug}/#deep-dive`);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(term.title);
    await expect(page.locator('#definition .notebook-prose > p')).toHaveCount(1);
    const article = page.locator('.term-deep-dive');
    await expect(article).toBeVisible();
    expect(await article.locator('h2').count()).toBeGreaterThan(1);
    expect(await article.locator('pre code').count()).toBeGreaterThan(0);
    expect(await article.locator('.footnotes li').count()).toBeGreaterThan(0);
    expect(await article.locator('a[href^="/examples/terms/"]').count()).toBeGreaterThan(0);
    const duplicateIds = await page.locator('[id]').evaluateAll((nodes) => {
      const seen = new Set<string>();
      return nodes.map((node) => node.id).filter((id) => {
        if (seen.has(id)) return true;
        seen.add(id);
        return false;
      });
    });
    expect(duplicateIds).toEqual([]);
    const references = page.locator('a[data-footnote-ref], a[data-footnote-backref], .term-sidebar a[href^="#"]');
    for (const link of await references.all()) {
      const hash = (await link.getAttribute('href'))!;
      expect(await page.evaluate((value) => document.getElementById(decodeURIComponent(value.slice(1))) !== null, hash), hash).toBe(true);
    }
    const danglingDescriptions = await page.locator('[aria-describedby]').evaluateAll((nodes) =>
      nodes.flatMap((node) => (node.getAttribute('aria-describedby') ?? '').split(/\s+/).filter((id) => id && !document.getElementById(id))),
    );
    expect(danglingDescriptions).toEqual([]);
    const check = article.locator('.knowledge-check');
    await expect(check).toHaveCount(1);
    await check.locator('summary').click();
    await expect(check).toHaveAttribute('open', '');
  });
}

test('two-depth links and quick-reference aliases work without JavaScript', async ({ browser }) => {
  const context = await browser.newContext({ javaScriptEnabled: false });
  const page = await context.newPage();
  await page.goto('/terms/');
  await expect(page.locator('.term-title-link')).toHaveCount(terms.length);
  await expect(page.locator('.term-depth-link')).toHaveCount(terms.length);
  await page.getByRole('link', { name: 'Deep dive into TCP', exact: true }).click();
  await expect(page).toHaveURL(/\/terms\/tcp\/#deep-dive$/);
  await expect(page.locator('#deep-dive')).toBeInViewport();
  await page.getByRole('navigation', { name: 'Reference depth' }).getByRole('link', { name: /Definition/ }).click();
  await expect(page.locator('#definition')).toBeInViewport();
  await page.goto('/notebook/tcp/');
  await page.getByRole('link', { name: 'Go deeper into TCP' }).click();
  await expect(page).toHaveURL(/\/terms\/tcp\/#deep-dive$/);
  await expect(page.locator('.term-deep-dive pre')).not.toHaveCount(0);
  await context.close();
});

for (const width of [320, 375, 768, 1440]) {
  test(`deep references fit ${width}px without losing content`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    for (const slug of ['tcp', 'cache-invalidation', 'condition-variable']) {
      await page.goto(`/terms/${slug}/#deep-dive`);
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
      await expect(page.locator('.term-deep-dive')).toBeVisible();
    }
    await page.goto('/notebook/condition-variable/');
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
  });
}

test('home restores the tilted system diagram and locally served technical fonts', async ({ page }) => {
  const externalFonts: string[] = [];
  page.on('request', (request) => {
    if (request.resourceType() === 'font' && new URL(request.url()).origin !== 'http://127.0.0.1:4322') externalFonts.push(request.url());
  });
  await page.goto('/');
  await page.evaluate(() => document.fonts.ready);
  await expect(page.locator('.system-sketch svg')).toBeVisible();
  const transform = await page.locator('.system-sketch').evaluate((node) => getComputedStyle(node).transform);
  expect(transform).not.toBe('none');
  expect(await page.evaluate(() => [...document.fonts].some((font) => font.family.includes('Overused Grotesk') && font.status === 'loaded'))).toBe(true);
  expect(await page.evaluate(() => [...document.fonts].some((font) => font.family.includes('IBM Plex Mono') && font.status === 'loaded'))).toBe(true);
  expect(externalFonts).toEqual([]);
  await page.goto('/system/');
  await expect(page.locator('.curriculum-map .module-card .section-icon')).toHaveCount(16);
  await expect(page.locator('.module-detail summary .section-icon')).toHaveCount(16);
  await page.locator('.curriculum-map .module-card').last().click();
  await expect(page.locator('#section-16')).toHaveAttribute('open', '');
});
