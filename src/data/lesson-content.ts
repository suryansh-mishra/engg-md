import type { MarkdownInstance } from 'astro';
import { curriculumLessons } from './learning-path';

export interface LessonMetadata {
  title: string;
  subtitle: string;
  description: string;
  readingTime: string;
}

export interface NoteMetadata {
  title: string;
  description: string;
}

const lessonFiles = import.meta.glob<MarkdownInstance<LessonMetadata>>('../lessons/*/*.md', { eager: true });
const noteFiles = import.meta.glob<MarkdownInstance<NoteMetadata>>('../notebook/*.md', { eager: true });

export const publishedLessons = curriculumLessons.flatMap((lesson) => {
  const document = lessonFiles[`../lessons/${lesson.sectionSlug}/${lesson.slug}.md`];
  return document ? [{ ...lesson, document }] : [];
});

export const notebookContent = Object.entries(noteFiles).map(([path, document]) => ({
  slug: path.slice('../notebook/'.length, -'.md'.length),
  document,
}));
