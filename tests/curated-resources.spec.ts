import { expect, test } from '@playwright/test';
import { curatedPlaylists, curatedReferences, resourceTracks } from '../src/data/curated-resources';

test('curated resources expose playlists, selected videos and named lesson connections', async ({ page, request }) => {
  await page.goto('/resources/');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('A few good sources.');
  await expect(page.locator('.playlist-card')).toHaveCount(curatedPlaylists.length);
  await expect(page.locator('.selected-videos li')).toHaveCount(curatedPlaylists.reduce((count, playlist) => count + playlist.videos.length, 0));
  await expect(page.locator('.reference-card')).toHaveCount(curatedReferences.length);
  for (const track of resourceTracks) await expect(page.locator(`#${track.id}`)).toBeVisible();
  const resources = [...curatedPlaylists, ...curatedPlaylists.flatMap((playlist) => playlist.videos), ...curatedReferences];
  for (const resource of resources) {
    expect(new URL(resource.url).protocol).toBe('https:');
    expect(resource.summary.trim().length).toBeGreaterThan(0);
    expect(resource.lessonPaths.length).toBeGreaterThan(0);
  }
  const links = page.locator('.resource-lessons a');
  for (const text of await links.allTextContents()) expect(text.replace('→', '').trim().length).toBeGreaterThan(0);
  for (const path of new Set(resources.flatMap((resource) => resource.lessonPaths))) {
    expect((await request.get(path)).status(), path).toBe(200);
  }
  await page.goto('/system/learn/consensus-and-quorums/');
  await expect(page.getByRole('heading', { name: 'Watch & read alongside', exact: true })).toBeVisible();
  await expect(page.locator('.curated-connections a[href*="youtube.com/watch"]')).not.toHaveCount(0);
});

test('resources and account navigation fit a narrow screen', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 812 });
  await page.goto('/resources/');
  await expect(page.getByRole('navigation', { name: 'Resource tracks' })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await expect(page.locator('.account-sign-in')).toBeVisible();
});
