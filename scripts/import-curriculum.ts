const input = process.argv[2];
if (!input) {
  throw new Error('Usage: bun run import:curriculum <path-to-curriculum.md>');
}

const source = await Bun.file(input).text();
const parts: { number: number; title: string }[] = [];
const modules: {
  number: number;
  title: string;
  part: number;
  lessons: { title: string; slug: string }[];
}[] = [];

for (const line of source.split('\n')) {
  const part = line.match(/^## Part (\d+): (.+)$/);
  const module = line.match(/^### Module (\d+): (.+)$/);
  const lesson = line.match(/^\d+\. \[(.+)\]\(https:\/\/fanout\.sh\/system\/archive\/([a-z0-9-]+)\)$/);
  if (part) {
    parts.push({ number: Number(part[1]), title: part[2]! });
  } else if (module) {
    const currentPart = parts.at(-1);
    if (!currentPart) throw new Error('Module appears before its part');
    modules.push({
      number: Number(module[1]),
      title: module[2]!,
      part: currentPart.number,
      lessons: [],
    });
  } else if (lesson) {
    const currentModule = modules.at(-1);
    if (!currentModule) throw new Error('Lesson appears before its module');
    currentModule.lessons.push({ title: lesson[1]!, slug: lesson[2]! });
  }
}

const lessons = modules.flatMap((module) => module.lessons);
const counts = [13, 13, 13, 14, 6, 13, 20, 10, 17, 13, 10, 8, 11, 13, 7, 8, 6, 5];
if (
  parts.length !== 3 || modules.length !== 18 || lessons.length !== 200 ||
  new Set(lessons.map((lesson) => lesson.slug)).size !== 200 ||
  modules.some((module, index) => module.number !== index + 1 || module.lessons.length !== counts[index])
) {
  throw new Error('Curriculum does not match the expected 18 modules and 200 unique lessons');
}

await Bun.write(
  new URL('../src/data/curriculum.json', import.meta.url),
  JSON.stringify({ parts, modules }, null, 2) + '\n',
);
console.log(`Imported ${modules.length} modules and ${lessons.length} lesson titles.`);
