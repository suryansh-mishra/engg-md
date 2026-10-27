import ForceGraph, { type LinkObject, type NodeObject } from 'force-graph';
import { generateKnowledgeGraph, internalPath, isKnowledgeGraph, type KnowledgeGraph, type KnowledgeNode, type KnowledgeLink } from '../../scripts/generate-knowledge-graph';
import { getPersonalStore, personalRecordUrl } from './personal-store';
import { required, showError, showStatus } from './personal-ui';
import { storageDescription } from './account';

type MapNode = KnowledgeNode & NodeObject;
interface MapLink extends LinkObject<MapNode> { kind: KnowledgeLink['kind']; }
const status = required<HTMLElement>(document, '#graph-status');
const canvas = required<HTMLElement>(document, '#graph-canvas');
const search = required<HTMLInputElement>(document, '#graph-search');
const group = required<HTMLSelectElement>(document, '#graph-group');
const includePersonal = required<HTMLInputElement>(document, '#graph-personal');
const list = required<HTMLElement>(document, '#graph-list');
const open = required<HTMLAnchorElement>(document, '#graph-open');
const focus = required<HTMLButtonElement>(document, '#graph-neighborhood');
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)').matches;
const duration = reducedMotion ? 0 : 350;
const styles = getComputedStyle(document.documentElement);
const palette: Record<string, string> = {
  'System design': styles.getPropertyValue('--graph-system').trim(),
  'Engg Reading': styles.getPropertyValue('--graph-reading').trim(),
  'Operating systems': styles.getPropertyValue('--graph-os').trim(),
  Networking: styles.getPropertyValue('--graph-network').trim(),
  'Deployments & Testing': styles.getPropertyValue('--graph-deploy').trim(),
  'Java & Low-Level Design': styles.getPropertyValue('--graph-java').trim(),
  Terms: styles.getPropertyValue('--graph-term').trim(),
  Self: styles.getPropertyValue('--graph-self').trim(),
  'Personal notes': styles.getPropertyValue('--graph-self').trim(),
};
let publicData: KnowledgeGraph;
let data: KnowledgeGraph;
let selected: string | undefined;
let hovered: string | undefined;
let localView = false;
let fitPending = true;
let graph: ForceGraph<MapNode, MapLink>;
let adjacency = new Map<string, Set<string>>();
const emptyNeighbors = new Set<string>();
let landmarkTerms = new Set<string>();
let labelBounds: { left: number; right: number; top: number; bottom: number }[] = [];
const clusterCenters: Record<string, [number, number]> = {
  'System design': [-165, -35], 'Engg Reading': [135, -135],
  'Operating systems': [145, 140], Networking: [-45, -190],
  'Deployments & Testing': [-65, 195], Terms: [0, 0],
  'Java & Low-Level Design': [285, -15],
  Self: [-225, 125], 'Personal notes': [-225, 125],
};

function edgeId(value: MapLink['source']): string {
  return typeof value === 'object' && value !== null ? value.id : String(value);
}
function adjacent(id: string): Set<string> {
  return adjacency.get(id) ?? emptyNeighbors;
}
function indexConnections() {
  adjacency = new Map();
  for (const link of data.links) {
    if (!adjacency.has(link.source)) adjacency.set(link.source, new Set());
    if (!adjacency.has(link.target)) adjacency.set(link.target, new Set());
    adjacency.get(link.source)!.add(link.target);
    adjacency.get(link.target)!.add(link.source);
  }
  landmarkTerms = new Set(data.nodes.filter((node) => node.kind === 'term')
    .sort((a, b) => adjacent(b.id).size - adjacent(a.id).size).slice(0, 8).map((node) => node.id));
}
function paintNode(node: MapNode, context: CanvasRenderingContext2D, scale: number) {
  const active = hovered ?? selected;
  const nearby = !active || node.id === active || adjacent(active).has(node.id);
  const radius = Math.max(2.6 / scale, node.id === active ? 7 : node.kind === 'term' ? 5 : 3.5);
  context.globalAlpha = nearby ? 1 : 0.22;
  context.fillStyle = palette[node.group] || styles.getPropertyValue('--accent').trim();
  context.beginPath();
  context.arc(node.x ?? 0, node.y ?? 0, radius, 0, Math.PI * 2);
  context.fill();
  if (node.id === active || (active && nearby) || scale > 2.1 || (!active && landmarkTerms.has(node.id))) {
    const label = node.title.length > 55 ? `${node.title.slice(0, 53)}…` : node.title;
    context.font = `${11 / scale}px ${styles.getPropertyValue('--mono')}`;
    context.textBaseline = 'middle';
    const x = (node.x ?? 0) + radius + 4 / scale;
    const width = context.measureText(label).width;
    const bounds = { left: x - 2 / scale, right: x + width + 2 / scale, top: (node.y ?? 0) - 9 / scale, bottom: (node.y ?? 0) + 9 / scale };
    if (node.id === active || !labelBounds.some((box) => bounds.left < box.right && bounds.right > box.left && bounds.top < box.bottom && bounds.bottom > box.top)) {
      labelBounds.push(bounds);
      context.fillStyle = styles.getPropertyValue('--paper').trim();
      context.fillRect(bounds.left, bounds.top, bounds.right - bounds.left, bounds.bottom - bounds.top);
      context.fillStyle = styles.getPropertyValue('--ink').trim();
      context.fillText(label, x, node.y ?? 0);
    }
  }
  context.globalAlpha = 1;
}
function choose(id: string) {
  const node = data.nodes.find((item) => item.id === id);
  if (!node) return;
  selected = id;
  required(document, '#graph-selection-heading').textContent = node.title;
  required(document, '#graph-selection-description').textContent = node.description;
  open.href = node.url;
  open.hidden = false;
  focus.hidden = false;
  const neighbors = adjacent(id);
  const links = required<HTMLElement>(document, '#graph-neighbors');
  links.replaceChildren();
  for (const neighbor of data.nodes.filter((item) => neighbors.has(item.id))) {
    const item = document.createElement('li');
    const link = document.createElement('a');
    link.href = neighbor.url;
    link.textContent = neighbor.title;
    item.append(link);
    links.append(item);
  }
  graph.nodeCanvasObject((...args) => paintNode(...args));
  if (localView) applyFilters();
}
function applyFilters() {
  const query = search.value.toLocaleLowerCase().trim();
  const neighbors = selected && localView ? adjacent(selected) : undefined;
  const nodes = data.nodes.filter((node) => (!group.value || node.group === group.value)
    && (includePersonal.checked || (node.kind !== 'document' && node.kind !== 'note'))
    && (!query || `${node.title} ${node.description}`.toLocaleLowerCase().includes(query))
    && (!neighbors || node.id === selected || neighbors.has(node.id)));
  const ids = new Set(nodes.map((node) => node.id));
  const links = data.links.filter((link) => ids.has(link.source) && ids.has(link.target));
  fitPending = true;
  graph.graphData({ nodes: nodes.map((node) => ({ ...node })), links: links.map((link) => ({ ...link })) });
  required(document, '#graph-count').textContent = `${nodes.length} pages`;
  list.replaceChildren();
  for (const node of nodes) {
    const item = document.createElement('li');
    const link = document.createElement('a');
    link.href = node.url;
    link.textContent = node.title;
    const tag = document.createElement('span');
    tag.textContent = node.group;
    link.append(tag);
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'graph-focus-button';
    button.textContent = '◎';
    button.setAttribute('aria-label', `Explore connections for ${node.title}`);
    button.addEventListener('click', () => { choose(node.id); localView = true; applyFilters(); });
    item.append(link, button);
    list.append(item);
  }
  if (!nodes.length) {
    const empty = document.createElement('li');
    empty.textContent = 'No pages match these filters.';
    list.append(empty);
  }
  const legend = required<HTMLElement>(document, '#graph-legend');
  legend.replaceChildren();
  for (const name of new Set(nodes.map((node) => node.group))) {
    const label = document.createElement('span');
    const dot = document.createElement('i');
    dot.style.background = palette[name] || styles.getPropertyValue('--accent').trim();
    label.append(dot, document.createTextNode(name));
    legend.append(label);
  }
}
async function mergePersonal() {
  const records = await getPersonalStore().list();
  const writing = records.filter((record) => record.kind === 'document' || record.kind === 'note');
  const privateDocuments = writing.map((record) => ({
    id: record.kind === 'document' ? internalPath(personalRecordUrl(record), '/self/')! : `private:${record.id}`,
    url: personalRecordUrl(record), title: record.title || 'Untitled',
    group: record.kind === 'document' ? 'Self' : 'Personal notes',
    kind: record.kind, description: `Private writing, stored in ${storageDescription()}.`, markdown: record.markdown,
  }));
  const personalGraph = generateKnowledgeGraph([
    ...publicData.nodes.map((node) => ({
      ...node, markdown: '',
      aliases: node.kind === 'term' ? [node.url.replace('/terms/', '/notebook/')] : [],
    })),
    ...privateDocuments,
  ]);
  const noteAttachments: KnowledgeLink[] = writing.flatMap((record) => {
    if (record.kind !== 'note') return [];
    const target = internalPath(record.resource, '/self/');
    return publicData.nodes.some((node) => node.id === target)
      ? [{ source: `private:${record.id}`, target: target!, kind: 'link' as const }] : [];
  });
  data = { version: 1, nodes: personalGraph.nodes, links: [...publicData.links, ...personalGraph.links, ...noteAttachments] };
  indexConnections();
}
async function initialize() {
  const response = await fetch('/knowledge-graph.json');
  if (!response.ok) throw new Error(`Cannot load the published graph (HTTP ${response.status}). The page directory remains available.`);
  const published: unknown = await response.json();
  if (!isKnowledgeGraph(published)) throw new Error('The graph file has an unsupported format. The page directory remains available.');
  publicData = published;
  data = publicData;
  indexConnections();
  graph = new ForceGraph<MapNode, MapLink>(canvas)
    .width(canvas.clientWidth).height(canvas.clientHeight)
    .nodeLabel((node) => { const label = document.createElement('span'); label.textContent = node.title; return label; })
    .nodeCanvasObject(paintNode)
    .onRenderFramePre(() => { labelBounds = []; })
    .nodePointerAreaPaint((node, color, context) => {
      context.fillStyle = color;
      context.beginPath();
      context.arc(node.x ?? 0, node.y ?? 0, Math.max(9, 10 / graph.zoom()), 0, Math.PI * 2);
      context.fill();
    })
    .linkColor((link) => selected && [edgeId(link.source), edgeId(link.target)].includes(selected)
      ? styles.getPropertyValue('--accent').trim() : styles.getPropertyValue('--graph-edge').trim())
    .linkLineDash((link) => link.kind === 'term' ? [2, 3] : null)
    .linkWidth(0.55).minZoom(0.15).maxZoom(8)
    .warmupTicks(reducedMotion ? 180 : 80).cooldownTicks(reducedMotion ? 0 : 140)
    .onNodeClick((node) => choose(node.id))
    .onNodeHover((node) => {
      hovered = node?.id;
      graph.nodeCanvasObject((...args) => paintNode(...args));
      canvas.style.cursor = node ? 'pointer' : 'grab';
    })
    .onEngineStop(() => { if (fitPending) { fitPending = false; graph.zoomToFit(duration, 48); } });
  graph.d3Force('charge')?.strength(-95);
  graph.d3Force('collection', (alpha) => {
    for (const node of graph.graphData().nodes) {
      const center = clusterCenters[node.group] ?? [0, 0];
      node.vx = (node.vx ?? 0) + (center[0]! - (node.x ?? 0)) * alpha * 0.055;
      node.vy = (node.vy ?? 0) + (center[1]! - (node.y ?? 0)) * alpha * 0.055;
    }
  });
  new ResizeObserver(() => { graph.width(canvas.clientWidth).height(canvas.clientHeight); }).observe(canvas);
  try { await mergePersonal(); }
  catch (error) { showError(status, error); }
  applyFilters();
  const focusId = new URLSearchParams(location.search).get('focus');
  if (focusId) { choose(focusId); localView = true; applyFilters(); }
  for (const control of [search, group, includePersonal]) control.addEventListener('input', applyFilters);
  required(document, '#graph-fit').addEventListener('click', () => graph.zoomToFit(duration, 48));
  required(document, '#graph-reset').addEventListener('click', () => {
    localView = false; selected = undefined; search.value = ''; group.value = '';
    open.hidden = true; focus.hidden = true;
    required(document, '#graph-selection-heading').textContent = 'Pick a starting point.';
    required(document, '#graph-neighbors').replaceChildren();
    applyFilters();
  });
  focus.addEventListener('click', () => { localView = true; applyFilters(); });
  getPersonalStore().subscribe(() => {
    void mergePersonal().then(applyFilters).catch((error: unknown) => showError(status, error));
  });
  canvas.dataset.ready = 'true';
  if (status.dataset.state !== 'error') showStatus(status, `${publicData.nodes.length} published pages. Your writing is added locally and never included in the public graph file.`);
}
void initialize().catch((error: unknown) => showError(status, error));
