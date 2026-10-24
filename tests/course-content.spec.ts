import { existsSync, readdirSync } from 'node:fs';
import { test, expect } from '@playwright/test';
import { curriculumLessons, foundationPath, sections } from '../src/data/learning-path';
import { notebookLessons, termGroups } from '../src/data/notebooks';

const contentCases = [
  ...curriculumLessons.map((lesson) => ({ ...lesson, path: foundationPath(lesson.slug) })),
  ...notebookLessons
    .filter((lesson) => existsSync(new URL(`../src/notebooks/${lesson.notebook.slug}/${lesson.slug}.md`, import.meta.url)))
    .map((lesson) => ({ ...lesson, sectionSlug: `${lesson.notebook.slug}/${lesson.sectionSlug}` })),
  ...termGroups.flatMap((group) => group.lessons.map((term) => ({
    ...term, sectionSlug: 'terms', path: `/terms/${term.slug}/`,
  }))),
];

function isNeutralColor(value: string) {
  const color = value.trim().toLowerCase().replace(/\s*!important$/, '');
  if (/^(none|transparent|black|white|gr[ae]y|lightgr[ae]y|darkgr[ae]y|dimgr[ae]y|silver|gainsboro|whitesmoke|inherit|currentcolor)$/.test(color)) return true;
  if (/^url\(#[-\w]+\)$/.test(color)) return true;
  if (/^#[\da-f]{3,4}$/.test(color)) return color[1] === color[2] && color[2] === color[3];
  if (/^#[\da-f]{6}([\da-f]{2})?$/.test(color)) return color.slice(1, 3) === color.slice(3, 5) && color.slice(3, 5) === color.slice(5, 7);
  const rgb = color.match(/^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:\s*[,/]\s*[\d.]+)?\s*\)$/);
  return !!rgb && Number(rgb[1]) === Number(rgb[2]) && Number(rgb[2]) === Number(rgb[3]);
}

test('the complete core curriculum has canonical sources and generated routes', async () => {
  const canonical = new Set(curriculumLessons.map((lesson) => `${lesson.sectionSlug}/${lesson.slug}.md`));
  for (const section of sections) {
    const directory = new URL(`../src/lessons/${section.slug}/`, import.meta.url);
    expect(existsSync(directory), `Missing section: ${section.slug}`).toBe(true);
    for (const filename of readdirSync(directory).filter((name) => name.endsWith('.md'))) {
      expect(canonical.has(`${section.slug}/${filename}`), `Unlisted lesson: ${section.slug}/${filename}`).toBe(true);
    }
  }
  for (const lesson of curriculumLessons) {
    expect(existsSync(new URL(`../src/lessons/${lesson.sectionSlug}/${lesson.slug}.md`, import.meta.url)), `Missing canonical source: ${lesson.slug}`).toBe(true);
    expect(existsSync(new URL(`../dist/client/system/learn/${lesson.slug}/index.html`, import.meta.url)), `Missing built route: ${lesson.slug}`).toBe(true);
  }
});

for (const lesson of contentCases) {
  test(`${lesson.sectionSlug}/${lesson.slug}: cited content and theme-independent diagrams`, async ({ page }) => {
    await page.goto(lesson.path);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(lesson.title);
    const article = page.locator('.lesson-prose');
    expect(await article.locator('a[data-footnote-ref]').count()).toBeGreaterThan(0);
    expect(await article.locator('.footnotes ol > li').count()).toBeGreaterThan(0);
    for (const citation of await article.locator('a[data-footnote-ref]').all()) {
      const href = await citation.getAttribute('href');
      expect(href).toMatch(/^#/);
      expect(await page.evaluate((hash) => !!document.getElementById(decodeURIComponent(hash!.slice(1))), href)).toBe(true);
    }
    const images = article.locator('.lesson-figure img');
    expect(await images.count()).toBeGreaterThan(0);
    for (const image of await images.all()) {
      await image.scrollIntoViewIfNeeded();
      await expect(image).toHaveJSProperty('complete', true);
      expect(await image.evaluate((element) => (element as HTMLImageElement).naturalWidth)).toBeGreaterThan(0);
      await expect(image).toHaveAttribute('alt', /.+/);
      const src = await image.getAttribute('src');
      expect(src).toMatch(/^\/images\/(?:lessons|notebooks|terms)\/.+\.svg$/);
      const response = await page.request.get(src!);
      expect(response.ok(), `Missing diagram: ${src}`).toBe(true);
      const inspection = await page.evaluate((source) => {
        const svg = new DOMParser().parseFromString(source, 'image/svg+xml');
        const attributes = [...svg.querySelectorAll('[fill], [stroke], [color]')].flatMap((element) =>
          ['fill', 'stroke', 'color'].flatMap((attribute) => element.hasAttribute(attribute) ? [element.getAttribute(attribute)!] : []),
        );
        const css = [...svg.querySelectorAll('style')].map((element) => element.textContent).join('\n')
          + [...svg.querySelectorAll('[style]')].map((element) => element.getAttribute('style')).join(';');
        const colors = [...css.matchAll(/(?:fill|stroke|color)\s*:\s*([^;}]+)/g)].map((match) => match[1]!);
        return {
          malformed: svg.querySelectorAll('parsererror').length,
          decoration: svg.querySelectorAll('linearGradient, radialGradient, filter, script, foreignObject').length,
          colors: [...attributes, ...colors],
        };
      }, await response.text());
      expect(inspection.malformed, `Malformed SVG: ${src}`).toBe(0);
      expect(inspection.decoration, `Keep diagrams simple and self-contained: ${src}`).toBe(0);
      for (const color of inspection.colors) expect(isNeutralColor(color), `Theme-dependent color ${color} in ${src}`).toBe(true);
      const clippedLabels = await page.evaluate((source) => {
        const svg = new DOMParser().parseFromString(source, 'image/svg+xml').documentElement;
        const host = document.createElement('div');
        host.style.cssText = 'all: initial; position: absolute; left: -20000px; top: 0;';
        const shadow = host.attachShadow({ mode: 'closed' });
        const diagram = document.importNode(svg, true);
        shadow.append(diagram);
        document.body.append(host);
        try {
          const canvas = diagram.getBoundingClientRect();
          return [...diagram.querySelectorAll('text')].filter((label) => {
            const bounds = label.getBoundingClientRect();
            return bounds.left < canvas.left - 2 || bounds.top < canvas.top - 2
              || bounds.right > canvas.right + 2 || bounds.bottom > canvas.bottom + 2;
          }).map((label) => label.textContent);
        } finally {
          host.remove();
        }
      }, await response.text());
      expect(clippedLabels, `Labels outside the SVG canvas: ${src}`).toEqual([]);
    }
    const question = article.locator('.knowledge-check');
    await expect(question).toHaveCount(1);
    await question.locator('summary').click();
    await expect(question).toHaveAttribute('open', '');
  });
}
