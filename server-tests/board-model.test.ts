import { expect, test } from 'bun:test';
import { boardExchange, emptyBoardPage, isBoardPages, parseBoardExchange } from '../src/lib/board-model';
import { isPersonalRecord } from '../src/lib/personal-model';

test('board exchange exposes native scene objects and round-trips sequences without account data', () => {
  const page = { ...emptyBoardPage(), title: 'Commit boundary', explanation: 'The response can be lost after commit.' };
  const exchange = boardExchange('Request journey', [page]);
  expect(typeof exchange.pages[0]!.scene).toBe('object');
  expect(parseBoardExchange(JSON.parse(JSON.stringify(exchange)))).toEqual({ title: 'Request journey', pages: [page] });
  expect(parseBoardExchange(JSON.parse(page.scene)).pages[0]!.scene).toBe(page.scene);
});

test('invalid scene types, duplicate steps and executable image formats cannot enter personal storage', () => {
  const page = emptyBoardPage();
  expect(isBoardPages([page, page])).toBe(false);
  expect(isBoardPages([{ ...page, scene: JSON.stringify({
    type: 'excalidraw', version: 2, appState: {}, files: {},
    elements: [{ id: 'embed', type: 'embeddable', x: 0, y: 0, width: 10, height: 10 }],
  }) }])).toBe(false);
  expect(isBoardPages([{ ...page, scene: JSON.stringify({
    type: 'excalidraw', version: 2, appState: {}, elements: [],
    files: { image: { id: 'image', mimeType: 'image/svg+xml', dataURL: 'data:image/svg+xml;base64,abc' } },
  }) }])).toBe(false);
  expect(isPersonalRecord({ id: 'board:test', kind: 'board', title: 'Sketch', resource: '/whiteboard/', revision: 0, updatedAt: new Date().toISOString(), pages: [page] })).toBe(true);
});
