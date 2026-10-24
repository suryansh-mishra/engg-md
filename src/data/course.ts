import curriculum from './curriculum.json';

export const { parts, modules } = curriculum;
export const lessons = modules.flatMap((module) =>
  module.lessons.map((lesson, index) => ({
    ...lesson,
    module,
    number: index + 1,
  })),
);

export const pad = (number: number) => String(number).padStart(2, '0');
export const moduleId = (number: number) => `module-${pad(number)}`;
export const lessonPath = (slug: string) => `/system/lessons/${slug}/`;
