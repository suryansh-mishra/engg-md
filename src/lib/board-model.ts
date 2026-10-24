export const boardByteLimit = 2_000_000;
const elementTypes = new Set(['rectangle', 'diamond', 'ellipse', 'text', 'arrow', 'line', 'freedraw', 'image', 'frame']);

export interface BoardPage {
  id: string;
  title: string;
  explanation: string;
  scene: string;
}

export function object(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function isBoardScene(value: unknown): boolean {
  if (!object(value) || value.type !== 'excalidraw' || value.version !== 2
    || !Array.isArray(value.elements) || value.elements.length > 2000
    || !object(value.appState) || !object(value.files)) return false;
  const ids = new Set<string>();
  for (const element of value.elements) {
    if (!object(element) || typeof element.id !== 'string' || !element.id || ids.has(element.id)
      || typeof element.type !== 'string' || !elementTypes.has(element.type)
      || !['x', 'y', 'width', 'height'].every((key) => typeof element[key] === 'number' && Number.isFinite(element[key]))
      || (element.type === 'text' && typeof element.text !== 'string')) return false;
    ids.add(element.id);
  }
  for (const [id, file] of Object.entries(value.files)) {
    if (!object(file) || file.id !== id || typeof file.dataURL !== 'string'
      || typeof file.mimeType !== 'string' || !/^image\/(?:png|jpeg|webp|gif)$/.test(file.mimeType)
      || !file.dataURL.startsWith(`data:${file.mimeType};base64,`)) return false;
  }
  return true;
}

export function parseBoardScene(source: string): unknown {
  const scene: unknown = JSON.parse(source);
  if (!isBoardScene(scene)) throw new Error('Use a valid Excalidraw scene: up to 2,000 elements, with PNG/JPEG/WebP/GIF images. Embedded websites and SVG image files are not supported.');
  return scene;
}

export function isBoardPages(value: unknown): value is BoardPage[] {
  if (!Array.isArray(value) || !value.length || value.length > 12) return false;
  const ids = new Set<string>();
  for (const page of value) {
    if (!object(page) || typeof page.id !== 'string' || !page.id || page.id.length > 100 || ids.has(page.id)
      || typeof page.title !== 'string' || page.title.length > 160
      || typeof page.explanation !== 'string' || page.explanation.length > 10_000
      || typeof page.scene !== 'string' || page.scene.length > boardByteLimit) return false;
    ids.add(page.id);
    try { parseBoardScene(page.scene); }
    catch { return false; }
  }
  return new TextEncoder().encode(JSON.stringify(value)).length <= boardByteLimit;
}

export function emptyBoardPage(): BoardPage {
  return {
    id: crypto.randomUUID(), title: 'Untitled step', explanation: '',
    scene: JSON.stringify({ type: 'excalidraw', version: 2, source: 'engg-md', elements: [], appState: { viewBackgroundColor: '#ffffff' }, files: {} }),
  };
}

export function boardExchange(title: string, pages: BoardPage[]) {
  return { format: 'engg-md-board', version: 1, title, pages: pages.map((page) => ({ ...page, scene: parseBoardScene(page.scene) })) };
}

export function parseBoardExchange(value: unknown): { title: string; pages: BoardPage[] } {
  if (object(value) && value.format === 'engg-md-board' && value.version === 1
    && typeof value.title === 'string' && value.title.length <= 240 && Array.isArray(value.pages)) {
    const pages = value.pages.map((page: unknown) => object(page) ? {
      ...page, scene: typeof page.scene === 'string' ? page.scene : JSON.stringify(page.scene),
    } : page);
    if (isBoardPages(pages)) return { title: value.title, pages };
  }
  if (isBoardScene(value)) return { title: 'Imported diagram', pages: [{ ...emptyBoardPage(), scene: JSON.stringify(value) }] };
  throw new Error('Import an engg-md board JSON or an Excalidraw .excalidraw file. The existing board was not changed.');
}
