import { test, expect } from '@playwright/test';
import { foundationLessons, foundationPath } from '../src/data/learning-path';

for (const lesson of foundationLessons) {
  test(`${lesson.title} has loaded diagrams and resolvable citations`, async ({ page }) => {
    await page.goto(foundationPath(lesson.slug));
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(lesson.title);
    const images = page.locator('.lesson-figure img');
    expect(await images.count()).toBeGreaterThan(0);
    for (const image of await images.all()) {
      await image.scrollIntoViewIfNeeded();
      await expect(image).toHaveJSProperty('complete', true);
      expect(await image.evaluate((element) => (element as HTMLImageElement).naturalWidth)).toBeGreaterThan(0);
      await expect(image).toHaveAttribute('alt', /.+/);
    }
    const citations = page.locator('a[data-footnote-ref]');
    expect(await citations.count()).toBeGreaterThan(0);
    for (const citation of await citations.all()) {
      const href = await citation.getAttribute('href');
      expect(href).toMatch(/^#/);
      expect(await page.evaluate((hash) => !!document.getElementById(decodeURIComponent(hash!.slice(1))), href)).toBe(true);
    }
    expect(await page.locator('.footnotes ol > li').count()).toBeGreaterThan(0);
    const question = page.locator('.knowledge-check').first();
    await question.locator('summary').click();
    await expect(question).toHaveAttribute('open', '');
    await expect(question.locator('p')).toBeVisible();
    await expect(page.locator('.section-reading-nav a[aria-current="page"]')).toHaveAttribute('href', foundationPath(lesson.slug));
  });
}

test('foundation lessons form an ordered path into the next section', async ({ page }) => {
  await page.goto('/system/');
  await page.getByRole('link', { name: 'Start with the foundations' }).click();
  await expect(page.locator('a[rel="prev"]')).toHaveCount(0);
  for (let index = 0; index < foundationLessons.length; index++) {
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(foundationLessons[index]!.title);
    if (index < foundationLessons.length - 1) await page.locator('a[rel="next"]').click();
  }
  await expect(page.locator('a[rel="next"]')).toHaveAttribute('href', foundationPath('requirements-and-invariants'));
  await page.locator('a[rel="prev"]').click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(foundationLessons[3].title);
});

test('protocol notes are linked one-paragraph references, not section lessons', async ({ page }) => {
  for (const protocol of ['tcp', 'tls', 'http', 'dns']) {
    await page.goto(foundationPath('follow-one-request'));
    await page.locator(`.lesson-prose a[href="/notebook/${protocol}/"]`).first().click();
    await expect(page).toHaveURL(new RegExp(`/notebook/${protocol}/$`));
    await expect(page.locator('.notebook-prose > p')).toHaveCount(1);
    await expect(page.locator('.notebook-prose img, .notebook-prose table')).toHaveCount(0);
    expect(await page.locator('a[data-footnote-ref]').count()).toBeGreaterThan(0);
  }
  await page.goto('/notebook/http/');
  await expect(page.locator('.notebook-prose')).toContainText('QUIC');
  await expect(page.locator('.notebook-prose')).toContainText('UDP');
});

test('the previous pilot URL opens the revised first lesson', async ({ page }) => {
  await page.goto('/system/preview/follow-one-request/');
  await expect(page).toHaveURL(/\/system\/learn\/follow-one-request\/$/);
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Follow one request');
});

for (const width of [375, 1440]) {
  test(`section content fits the viewport at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    for (const lesson of foundationLessons) {
      await page.goto(foundationPath(lesson.slug));
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    }
    await expect(page.locator('.lesson-prose table tbody tr')).not.toHaveCount(0);
    await page.goto(foundationPath('follow-one-request'));
    if (width === 375) {
      const figure = page.locator('.lesson-figure').first();
      expect(await figure.evaluate((element) => element.scrollWidth > element.clientWidth)).toBe(true);
      await figure.focus();
      await page.keyboard.press('ArrowRight');
      await expect.poll(() => figure.evaluate((element) => element.scrollLeft)).toBeGreaterThan(0);
    }
    await page.goto('/notebook/http/');
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  });
}
