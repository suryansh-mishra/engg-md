import { generateKnowledgeGraph, type GraphDocument } from '../../scripts/generate-knowledge-graph';
import { foundationPath } from './learning-path';
import { publishedLessons } from './lesson-content';
import { publishedNotebookLessons, publishedTerms } from './notebook-content';

const documents: GraphDocument[] = [
  ...publishedLessons.map((lesson) => ({
    id: foundationPath(lesson.slug), url: foundationPath(lesson.slug),
    title: lesson.title, description: lesson.document.frontmatter.description,
    group: 'System design', kind: 'lesson' as const, markdown: lesson.document.rawContent(),
  })),
  ...publishedNotebookLessons.map((lesson) => ({
    id: lesson.path, url: lesson.path, title: lesson.title,
    description: lesson.document.frontmatter.description, group: lesson.notebook.title,
    kind: 'lesson' as const, markdown: lesson.document.rawContent(),
  })),
  ...publishedTerms.map((term) => ({
    id: `/terms/${term.slug}/`, url: `/terms/${term.slug}/`, title: term.document.frontmatter.title,
    description: term.document.frontmatter.description, group: 'Terms', kind: 'term' as const,
    markdown: `${term.document.rawContent()}\n${term.deepDive?.rawContent() ?? ''}`,
    aliases: [`/notebook/${term.slug}/`],
  })),
];

export const knowledgeGraph = generateKnowledgeGraph(documents);

const byId = new Map(knowledgeGraph.nodes.map((node) => [node.id, node]));

export function connectionsFor(resource: string) {
  const id = resource.startsWith('/notebook/') ? resource.replace('/notebook/', '/terms/') : resource;
  const outgoing = knowledgeGraph.links.filter((link) => link.source === id);
  const incoming = knowledgeGraph.links.filter((link) => link.target === id);
  return {
    id,
    terms: outgoing.filter((link) => byId.get(link.target)?.kind === 'term').map((link) => byId.get(link.target)!),
    links: outgoing.filter((link) => byId.get(link.target)?.kind !== 'term').map((link) => byId.get(link.target)!),
    backlinks: incoming.map((link) => ({ ...byId.get(link.source)!, inferred: link.kind === 'term' })),
  };
}
