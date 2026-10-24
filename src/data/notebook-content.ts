import type { MarkdownInstance } from 'astro';
import type { LessonMetadata, NoteMetadata } from './lesson-content';
import { notebookContent } from './lesson-content';
import { notebookLessons, termGroups } from './notebooks';

const documents = import.meta.glob<MarkdownInstance<LessonMetadata>>('../notebooks/*/*.md', { eager: true });
const deepDives: Partial<Record<string, MarkdownInstance<NoteMetadata & { readingTime: string }>>> =
  import.meta.glob<MarkdownInstance<NoteMetadata & { readingTime: string }>>('../term-deep-dives/*.md', { eager: true });

export const publishedNotebookLessons = notebookLessons.flatMap((lesson) => {
  const document = documents[`../notebooks/${lesson.notebook.slug}/${lesson.slug}.md`];
  return document ? [{ ...lesson, document }] : [];
});

const notes = new Map(notebookContent.map((note) => [note.slug, note]));

export const publishedTerms = termGroups.flatMap((group) =>
  group.lessons.flatMap((term) => {
    const note = notes.get(term.slug);
    return note ? [{
      ...note,
      groupTitle: group.title,
      groupSlug: group.slug,
      deepDive: deepDives[`../term-deep-dives/${term.slug}.md`],
    }] : [];
  }),
);
