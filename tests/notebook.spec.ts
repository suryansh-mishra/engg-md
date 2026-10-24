import { test, expect } from '@playwright/test';

test('home opens the published section and separates the unwritten roadmap', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('link', { name: 'Explore curriculum' }).click();
  await expect(page.getByRole('heading', { name: 'System design.' })).toBeVisible();
  await expect(page.locator('.foundation-lesson-list li')).toHaveCount(5);
  await expect(page.locator('.module-detail')).toHaveCount(16);
  await expect(page.locator('.lesson-list li')).toHaveCount(155);
  await expect(page.locator('.planned-lesson a')).toHaveCount(0);
  await expect(page.locator('.foundation-lesson-list')).not.toContainText(/TCP|TLS|HTTP|DNS/);
  await expect(page.locator('.curriculum-provenance')).toHaveCount(0);
  await page.goto('/system/legacy/');
  await expect(page.locator('.module-card')).toHaveCount(18);
  await expect(page.locator('.lesson-list li')).toHaveCount(200);
  await page.locator('.module-card').filter({ hasText: 'Engineering case studies' }).click();
  await expect(page.locator('#module-18')).toHaveAttribute('open', '');
  await expect(page.getByRole('link', { name: /Case: Instagram's first architecture/ })).toBeVisible();
});

test('original unwritten routes retain next, previous and inventory navigation', async ({ page }) => {
  await page.goto('/system/lessons/requirements-clarification/');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Requirements clarification');
  await expect(page.locator('.lesson-content')).toBeEmpty();
  await expect(page.locator('a[rel="prev"]')).toHaveCount(0);
  await page.locator('a[rel="next"]').click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Logical system design');
  await page.locator('a[rel="prev"]').click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Requirements clarification');
  await page.getByRole('link', { name: 'Back to Foundations' }).click();
  await expect(page.locator('#module-01')).toHaveAttribute('open', '');
  await page.goto('/system/lessons/case-gitlab-database-incident/');
  await expect(page.locator('a[rel="next"]')).toHaveCount(0);
  await expect(page.getByRole('link', { name: /BACK TO THE MAP/ })).toBeVisible();
});

test('module deep links work directly and with keyboard navigation', async ({ page }) => {
  await page.goto('/system/legacy/#module-07');
  await expect(page.locator('#module-07')).toHaveAttribute('open', '');
  const card = page.locator('.module-card').filter({ hasText: 'Caching and fast reads' });
  await card.focus();
  await page.keyboard.press('Enter');
  await expect(page.locator('#module-05')).toHaveAttribute('open', '');
});

for (const width of [375, 768, 1440]) {
  test(`pages fit the viewport at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    for (const path of ['/', '/system/', '/system/legacy/', '/system/lessons/availability-durability-consistency-cost/']) {
      await page.goto(path);
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    }
  });
}
