import type { TextAnchor } from './personal-store';

function textNodes(root: HTMLElement): Text[] {
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  const nodes: Text[] = [];
  while (walker.nextNode()) nodes.push(walker.currentNode as Text);
  return nodes;
}

export function captureAnchor(root: HTMLElement, selection: Selection): TextAnchor | undefined {
  if (selection.rangeCount !== 1 || selection.isCollapsed) return;
  const range = selection.getRangeAt(0);
  if (!root.contains(range.startContainer) || !root.contains(range.endContainer)) return;
  const exact = range.toString();
  if (!exact.trim()) return;
  if (exact.length > 5000) throw new Error('Select a passage of at most 5,000 characters.');
  const before = document.createRange();
  before.selectNodeContents(root);
  before.setEnd(range.startContainer, range.startOffset);
  const start = before.toString().length;
  const text = root.textContent ?? '';
  return { exact, start, end: start + exact.length, prefix: text.slice(Math.max(0, start - 48), start), suffix: text.slice(start + exact.length, start + exact.length + 48) };
}

export function resolveAnchor(root: HTMLElement, anchor: TextAnchor): { range: Range; start: number; end: number } | undefined {
  const text = root.textContent ?? '';
  const candidates: { start: number; score: number }[] = [];
  let start = text.indexOf(anchor.exact);
  while (start >= 0) {
    const prefix = text.slice(Math.max(0, start - anchor.prefix.length), start);
    const suffix = text.slice(start + anchor.exact.length, start + anchor.exact.length + anchor.suffix.length);
    candidates.push({ start, score: Number(prefix === anchor.prefix) + Number(suffix === anchor.suffix) });
    start = text.indexOf(anchor.exact, start + 1);
  }
  candidates.sort((a, b) => b.score - a.score);
  const best = candidates[0];
  if (!best || (candidates.length > 1 && best.score <= candidates[1]!.score)) return;
  const end = best.start + anchor.exact.length;
  const range = document.createRange();
  let offset = 0;
  let foundStart = false;
  for (const node of textNodes(root)) {
    const next = offset + node.length;
    if (!foundStart && best.start >= offset && best.start < next) {
      range.setStart(node, best.start - offset);
      foundStart = true;
    }
    if (foundStart && end <= next) {
      range.setEnd(node, end - offset);
      return { range, start: best.start, end };
    }
    offset = next;
  }
}

export function paintAnchors(root: HTMLElement, anchors: TextAnchor[]): number {
  for (const mark of root.querySelectorAll('mark[data-personal-highlight]')) {
    const parent = mark.parentNode;
    mark.replaceWith(...mark.childNodes);
    parent?.normalize();
  }
  const seen = new Set<string>();
  let unresolved = 0;
  const resolved = anchors.flatMap((anchor) => {
    const result = resolveAnchor(root, anchor);
    if (!result) { unresolved++; return []; }
    const key = `${result.start}:${result.end}`;
    if (seen.has(key)) return [];
    seen.add(key);
    return [result];
  });
  if (typeof Highlight === 'function' && CSS.highlights) {
    CSS.highlights.set('engg-notes', new Highlight(...resolved.map(({ range }) => range)));
  } else {
    for (const { start, end } of resolved) {
      let offset = 0;
      const spans = textNodes(root).map((node) => {
        const span = { node, start: offset, end: offset + node.length };
        offset = span.end;
        return span;
      });
      for (const span of spans.reverse()) {
        const from = Math.max(start, span.start) - span.start;
        const to = Math.min(end, span.end) - span.start;
        if (to <= from) continue;
        span.node.splitText(to);
        const middle = span.node.splitText(from);
        const mark = document.createElement('mark');
        mark.dataset.personalHighlight = '';
        middle.replaceWith(mark);
        mark.append(middle);
      }
    }
  }
  return unresolved;
}
