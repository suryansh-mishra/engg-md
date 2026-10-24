import { fromMarkdown } from 'mdast-util-from-markdown';

export interface KnowledgeNode {
  id: string;
  url: string;
  title: string;
  group: string;
  kind: 'lesson' | 'term' | 'document' | 'note';
  description: string;
}

export interface KnowledgeLink {
  source: string;
  target: string;
  kind: 'link' | 'term';
}

export interface KnowledgeGraph {
  version: 1;
  nodes: KnowledgeNode[];
  links: KnowledgeLink[];
}

export interface GraphDocument extends KnowledgeNode {
  markdown: string;
  aliases?: string[];
}

function object(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function isKnowledgeGraph(value: unknown): value is KnowledgeGraph {
  if (!object(value) || value.version !== 1 || !Array.isArray(value.nodes) || !Array.isArray(value.links)) return false;
  const nodes: unknown[] = value.nodes;
  const links: unknown[] = value.links;
  const validNodes = nodes.every((node): node is KnowledgeNode => object(node)
    && ['id', 'url', 'title', 'group', 'description'].every((key) => typeof node[key] === 'string')
    && typeof node.kind === 'string' && ['lesson', 'term', 'document', 'note'].includes(node.kind));
  if (!validNodes) return false;
  const ids = new Set(nodes.map((node) => node.id));
  return ids.size === nodes.length && links.every((link) => object(link)
    && typeof link.source === 'string' && ids.has(link.source)
    && typeof link.target === 'string' && ids.has(link.target)
    && (link.kind === 'link' || link.kind === 'term'));
}

interface MarkdownNode {
  type: string;
  url?: string;
  identifier?: string;
  value?: string;
  children?: MarkdownNode[];
}

function walk(node: MarkdownNode, visitor: (node: MarkdownNode) => void) {
  visitor(node);
  for (const child of node.children ?? []) walk(child, visitor);
}

export function internalPath(href: string, source: string): string | undefined {
  const base = new URL(source, 'https://notebook.invalid');
  const url = new URL(href, base);
  if (url.origin !== base.origin) return;
  if (url.pathname === '/self/' && url.hash) return `/self/${url.hash.replace(/%3a/gi, ':')}`;
  return `${url.pathname.replace(/\/+$/, '')}/`;
}

export function generateKnowledgeGraph(documents: GraphDocument[]): KnowledgeGraph {
  const nodes = documents.map(({ markdown: _markdown, aliases: _aliases, ...node }) => node);
  const ids = new Set(nodes.map((node) => node.id));
  if (ids.size !== nodes.length) throw new Error('Duplicate canonical node in the notebook graph.');
  const aliases = new Map(documents.flatMap((doc) => (doc.aliases ?? []).map((alias) => [alias, doc.id] as const)));
  const edges = new Map<string, KnowledgeLink>();
  const terms = documents.filter((doc) => doc.kind === 'term').map((doc) => {
    const names = [doc.title, doc.id.split('/').filter(Boolean).at(-1)!.replaceAll('-', ' ')];
    const escaped = [...new Set(names)].map((name) => name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
    return { id: doc.id, pattern: new RegExp(`\\b(?:${escaped.join('|')})(?:s)?\\b`, 'i') };
  });
  for (const doc of documents) {
    const tree = fromMarkdown(doc.markdown);
    const definitions = new Map<string, string>();
    const text: string[] = [];
    walk(tree, (node) => {
      if (node.type === 'definition' && node.identifier && node.url) definitions.set(node.identifier, node.url);
    });
    const addLink = (href: string) => {
      const path = internalPath(href, doc.url);
      const target = path && (aliases.get(path) ?? path);
      if (!target || !ids.has(target) || target === doc.id) return;
      edges.set(`${doc.id}\0${target}`, { source: doc.id, target, kind: 'link' });
    };
    walk(tree, (node) => {
      if (node.type === 'link' && node.url) addLink(node.url);
      if (node.type === 'linkReference' && node.identifier) {
        const href = definitions.get(node.identifier);
        if (href) addLink(href);
      }
      if (node.type === 'html' && node.value) {
        for (const match of node.value.matchAll(/\bhref\s*=\s*["']([^"']+)["']/g)) addLink(match[1]!);
      }
      if (node.type === 'text' && node.value) text.push(node.value);
    });
    const prose = text.join(' ');
    for (const term of terms) {
      const key = `${doc.id}\0${term.id}`;
      if (term.id !== doc.id && !edges.has(key) && term.pattern.test(prose)) {
        edges.set(key, { source: doc.id, target: term.id, kind: 'term' });
      }
    }
  }
  return { version: 1, nodes, links: [...edges.values()].sort((a, b) => a.source.localeCompare(b.source) || a.target.localeCompare(b.target)) };
}
