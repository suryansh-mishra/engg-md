export interface TextAnchor {
  exact: string;
  prefix: string;
  suffix: string;
  start: number;
  end: number;
}

interface RecordBase {
  id: string;
  resource: string;
  revision: number;
  updatedAt: string;
}

export interface CompletionRecord extends RecordBase { kind: 'completion'; completed: boolean; }
export interface NoteRecord extends RecordBase { kind: 'note'; title: string; markdown: string; anchor?: TextAnchor; }
export interface HighlightRecord extends RecordBase { kind: 'highlight'; anchor: TextAnchor; }
export interface DocumentRecord extends RecordBase { kind: 'document'; title: string; markdown: string; }
export interface BoardRecord extends RecordBase { kind: 'board'; title: string; pages: BoardPage[]; }
export type PersonalRecord = CompletionRecord | NoteRecord | HighlightRecord | DocumentRecord | BoardRecord;

// Compare revisions atomically; never reuse one. Highlight creation must reuse an existing passage atomically.
export interface PersonalStore {
  list(): Promise<PersonalRecord[]>;
  save<T extends PersonalRecord>(record: T, expectedRevision: number | null): Promise<T>;
  remove(id: string, expectedRevision: number): Promise<void>;
  subscribe(listener: () => void): () => void;
}

export class RevisionConflict extends Error {
  constructor() {
    super('This item changed in another tab or device. Your edits are still here. Reload the saved item before replacing it.');
    this.name = 'RevisionConflict';
  }
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isAnchor(value: unknown): value is TextAnchor {
  return isObject(value) && typeof value.exact === 'string' && value.exact.length > 0
    && typeof value.prefix === 'string' && typeof value.suffix === 'string'
    && Number.isSafeInteger(value.start) && Number.isSafeInteger(value.end)
    && Number(value.start) >= 0 && Number(value.end) - Number(value.start) === value.exact.length;
}

export function isPersonalRecord(value: unknown): value is PersonalRecord {
  if (!isObject(value) || typeof value.id !== 'string' || !value.id
    || typeof value.resource !== 'string' || !/^\/(?!\/)/.test(value.resource) || value.resource.includes('\\')
    || !Number.isSafeInteger(value.revision) || Number(value.revision) < 0
    || typeof value.updatedAt !== 'string' || !Number.isFinite(Date.parse(value.updatedAt))) return false;
  if (typeof value.kind !== 'string' || !value.id.startsWith(`${value.kind}:`)) return false;
  if (value.kind === 'completion') return typeof value.completed === 'boolean' && value.id === `completion:${value.resource}`;
  if (value.kind === 'highlight') return isAnchor(value.anchor);
  if (value.kind === 'board') return typeof value.title === 'string' && value.title.length <= 240 && isBoardPages(value.pages);
  if (value.kind === 'note' || value.kind === 'document') {
    return typeof value.title === 'string' && typeof value.markdown === 'string'
      && (value.kind === 'document' || value.anchor === undefined || isAnchor(value.anchor));
  }
  return false;
}

export function highlightIdentity(record: HighlightRecord): string {
  const { exact, prefix, suffix, start } = record.anchor;
  return JSON.stringify(['highlight', record.resource, exact, prefix, suffix, start]);
}
import { isBoardPages, type BoardPage } from './board-model';
