import { createHash } from 'node:crypto';
import { MongoServerError, type Db } from 'mongodb';
import { highlightIdentity, isPersonalRecord, RevisionConflict, type PersonalRecord } from '../lib/personal-model';
import { HttpError } from './http';

interface StoredRecord { ownerId: string; record: PersonalRecord; passageKey?: string; }
interface Counter { _id: string; value: number; }
interface WriteWindow { _id: string; count: number; expiresAt: Date; }

export function parseRecord(value: unknown): PersonalRecord {
  if (!isPersonalRecord(value) || value.id.length > 512 || value.resource.length > 2048 || value.id.includes('\0')) {
    throw new HttpError(400, 'The saved item has an invalid format.');
  }
  const base = { id: value.id, resource: value.resource, revision: value.revision, updatedAt: value.updatedAt };
  const anchor = (value.kind === 'note' || value.kind === 'highlight') && value.anchor;
  if (anchor && (anchor.exact.length > 5000 || anchor.prefix.length > 48 || anchor.suffix.length > 48)) {
    throw new HttpError(400, 'Passage anchors must use at most 5,000 selected characters and 48 characters of context.');
  }
  const cleanAnchor = anchor ? { exact: anchor.exact, prefix: anchor.prefix, suffix: anchor.suffix, start: anchor.start, end: anchor.end } : undefined;
  if (value.kind === 'completion') return { ...base, kind: value.kind, completed: value.completed };
  if (value.kind === 'board') return {
    ...base, kind: 'board', title: value.title,
    pages: value.pages.map(({ id, title, explanation, scene }) => ({ id, title, explanation, scene })),
  };
  if (value.kind === 'highlight' && cleanAnchor) return { ...base, kind: value.kind, anchor: cleanAnchor };
  if (value.kind === 'note' || value.kind === 'document') {
    if (value.title.length > 240) throw new HttpError(400, 'Titles must be at most 240 characters.');
    return value.kind === 'note'
      ? { ...base, kind: value.kind, title: value.title, markdown: value.markdown, ...(cleanAnchor ? { anchor: cleanAnchor } : {}) }
      : { ...base, kind: value.kind, title: value.title, markdown: value.markdown };
  }
  throw new HttpError(400, 'The saved item has an invalid format.');
}

export class MongoPersonalStore {
  private records;
  private counters;
  private windows;
  private initialized: Promise<unknown>;

  constructor(db: Db) {
    this.records = db.collection<StoredRecord>('personalRecords');
    this.counters = db.collection<Counter>('personalRevisions');
    this.windows = db.collection<WriteWindow>('personalWriteWindows');
    this.initialized = Promise.all([
      this.records.createIndex({ ownerId: 1, 'record.id': 1 }, { unique: true }),
      this.records.createIndex({ ownerId: 1, passageKey: 1 }, { unique: true, partialFilterExpression: { passageKey: { $type: 'string' } } }),
      this.windows.createIndex({ expiresAt: 1 }, { expireAfterSeconds: 0 }),
    ]);
  }

  async ready() { await this.initialized; return this; }

  async allowWrite(ownerId: string) {
    await this.initialized;
    const minute = Math.floor(Date.now() / 60_000);
    const window = await this.windows.findOneAndUpdate(
      { _id: `${ownerId}:${minute}` },
      { $inc: { count: 1 }, $setOnInsert: { expiresAt: new Date((minute + 2) * 60_000) } },
      { upsert: true, returnDocument: 'after' },
    );
    if (!window || window.count > 120) throw new HttpError(429, 'Too many saves. Wait a minute before trying again; your editor contents are still here.');
  }

  private async nextRevision(ownerId: string) {
    const counter = await this.counters.findOneAndUpdate({ _id: ownerId }, { $inc: { value: 1 } }, { upsert: true, returnDocument: 'after' });
    if (!counter || !Number.isSafeInteger(counter.value) || counter.value < 1) throw new Error('The personal revision counter is exhausted.');
    return counter.value;
  }

  async listPage(ownerId: string, after = '') {
    await this.initialized;
    const rows = await this.records.find({ ownerId, ...(after ? { 'record.id': { $gt: after } } : {}) })
      .sort({ 'record.id': 1 }).limit(50).toArray();
    const records: PersonalRecord[] = [];
    let bytes = 0;
    for (const row of rows) {
      const size = Buffer.byteLength(JSON.stringify(row.record));
      if (records.length && bytes + size > 1_000_000) break;
      if (!isPersonalRecord(row.record)) throw new Error('A cloud record has an invalid format.');
      records.push(row.record);
      bytes += size;
    }
    const more = records.length < rows.length || rows.length === 50;
    return { records, nextCursor: more ? records.at(-1)!.id : null };
  }

  async save(ownerId: string, record: PersonalRecord, expectedRevision: number | null): Promise<PersonalRecord> {
    await this.initialized;
    const revision = await this.nextRevision(ownerId);
    const saved = { ...record, revision, updatedAt: new Date().toISOString() };
    const passageKey = record.kind === 'highlight' ? createHash('sha256').update(highlightIdentity(record)).digest('hex') : undefined;
    const row = { ownerId, record: saved, ...(passageKey ? { passageKey } : {}) };
    try {
      if (expectedRevision === null) await this.records.insertOne(row);
      else {
        const result = await this.records.replaceOne({ ownerId, 'record.id': record.id, 'record.revision': expectedRevision }, row);
        if (!result.matchedCount) throw new RevisionConflict();
      }
    } catch (error) {
      if (!(error instanceof MongoServerError) || error.code !== 11000) throw error;
      if (expectedRevision === null && passageKey) {
        const duplicate = await this.records.findOne({ ownerId, passageKey });
        if (duplicate && duplicate.record.id !== record.id) return duplicate.record;
      }
      throw new RevisionConflict();
    }
    return saved;
  }

  async remove(ownerId: string, id: string, expectedRevision: number) {
    await this.initialized;
    await this.nextRevision(ownerId);
    const result = await this.records.deleteOne({ ownerId, 'record.id': id, 'record.revision': expectedRevision });
    if (!result.deletedCount) throw new RevisionConflict();
  }
}
