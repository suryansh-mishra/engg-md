import { isPersonalRecord, RevisionConflict, type PersonalRecord, type PersonalStore, type HighlightRecord, type NoteRecord, type DocumentRecord, type BoardRecord } from './personal-model';
import { RoutedPersonalStore } from './remote-personal-store';
export * from './personal-model';

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

const counterId = 'engg-md:revision-counter';
interface RevisionCounter { id: typeof counterId; kind: 'internal-revision-counter'; value: number; }
function isRevisionCounter(value: unknown): value is RevisionCounter {
  return isObject(value) && value.id === counterId && value.kind === 'internal-revision-counter'
    && Number.isSafeInteger(value.value) && Number(value.value) >= 0;
}

function highlightPassage(record: HighlightRecord): IDBValidKey[] {
  const { exact, prefix, suffix, start } = record.anchor;
  return ['highlight', record.resource, exact, prefix, suffix, start];
}

export class IndexedDbPersonalStore implements PersonalStore {
  private database: Promise<IDBDatabase> | undefined;
  private listeners = new Set<() => void>();
  private channel = typeof BroadcastChannel === 'function' ? new BroadcastChannel('engg-md-personal-v1') : undefined;

  constructor() {
    if (this.channel) this.channel.onmessage = () => this.notify(false);
    window.addEventListener('focus', () => this.notify(false));
  }

  private open(): Promise<IDBDatabase> {
    if (!this.database) this.database = new Promise((resolve, reject) => {
      const request = indexedDB.open('engg-md-personal', 3);
      request.onupgradeneeded = () => {
        const store = request.result.objectStoreNames.contains('records')
          ? request.transaction!.objectStore('records')
          : request.result.createObjectStore('records', { keyPath: 'id' });
        store.createIndex('highlight-passage', ['kind', 'resource', 'anchor.exact', 'anchor.prefix', 'anchor.suffix', 'anchor.start']);
        const seen = new Set<string>();
        let maximumRevision = 0;
        let invalidCounter = false;
        const cursor = store.openCursor();
        cursor.onsuccess = () => {
          const entry = cursor.result;
          if (!entry) {
            if (!invalidCounter && maximumRevision > 0) store.put({ id: counterId, kind: 'internal-revision-counter', value: maximumRevision } satisfies RevisionCounter);
            return;
          }
          const record: unknown = entry.value;
          if (isRevisionCounter(record)) maximumRevision = Math.max(maximumRevision, record.value);
          else if (isPersonalRecord(record)) maximumRevision = Math.max(maximumRevision, record.revision);
          else if (entry.primaryKey === counterId) invalidCounter = true;
          if (isPersonalRecord(record) && record.kind === 'highlight') {
            const key = JSON.stringify(highlightPassage(record));
            if (seen.has(key)) entry.delete();
            else seen.add(key);
          }
          entry.continue();
        };
      };
      request.onsuccess = () => {
        request.result.onversionchange = () => request.result.close();
        resolve(request.result);
      };
      request.onerror = () => reject(request.error ?? new Error('Cannot open browser storage.'));
      request.onblocked = () => reject(new Error('Browser storage is blocked by another tab. Close older notebook tabs and reload.'));
    });
    return this.database;
  }

  async list(): Promise<PersonalRecord[]> {
    const database = await this.open();
    return new Promise((resolve, reject) => {
      const request = database.transaction('records').objectStore('records').getAll();
      request.onsuccess = () => {
        const values: unknown[] = request.result.filter((value: unknown) => !isRevisionCounter(value));
        if (!values.every(isPersonalRecord)) {
          reject(new Error('Personal storage contains an unrecognized record. Nothing has been overwritten.'));
          return;
        }
        resolve(values);
      };
      request.onerror = () => reject(request.error ?? new Error('Cannot read personal storage.'));
    });
  }

  private async mutate<T>(id: string, revision: number | null, action: (store: IDBObjectStore, nextRevision: number) => T, highlight?: {
    record: HighlightRecord;
    reuse: (record: HighlightRecord) => T;
  }): Promise<T> {
    const database = await this.open();
    const result = await new Promise<T>((resolve, reject) => {
      const transaction = database.transaction('records', 'readwrite');
      const store = transaction.objectStore('records');
      const request = store.get(id);
      let failure: Error | undefined;
      let value: T;
      const fail = (error: Error) => { failure = error; transaction.abort(); };
      const apply = (lastRevision: number) => {
        if (lastRevision >= Number.MAX_SAFE_INTEGER) { fail(new Error('The personal revision counter is exhausted. Nothing was changed.')); return; }
        try {
          const nextRevision = lastRevision + 1;
          store.put({ id: counterId, kind: 'internal-revision-counter', value: nextRevision } satisfies RevisionCounter);
          value = action(store, nextRevision);
        } catch (error) {
          fail(error instanceof Error ? error : new Error('The personal-data write failed.'));
        }
      };
      const write = () => {
        const counter = store.get(counterId);
        counter.onsuccess = () => {
          const saved: unknown = counter.result;
          if (isRevisionCounter(saved)) apply(saved.value);
          else if (saved !== undefined) fail(new Error('The personal revision counter is invalid. Nothing was changed.'));
          else {
            const initial = store.getAll();
            initial.onsuccess = () => {
              const records: unknown[] = initial.result;
              if (!records.every(isPersonalRecord)) { fail(new Error('Personal storage contains an unrecognized record. Nothing was changed.')); return; }
              apply(records.reduce((maximum, record) => Math.max(maximum, record.revision), 0));
            };
          }
        };
      };
      request.onsuccess = () => {
        const previous: unknown = request.result;
        if (previous !== undefined && !isPersonalRecord(previous)) {
          fail(new Error('The saved item has an unrecognized format. Nothing has been overwritten.'));
        } else if ((previous === undefined ? null : previous.revision) !== revision) {
          fail(new RevisionConflict());
        } else if (highlight) {
          const existing = store.index('highlight-passage').get(highlightPassage(highlight.record));
          existing.onsuccess = () => {
            const duplicate: unknown = existing.result;
            if (duplicate === undefined || (isPersonalRecord(duplicate) && duplicate.id === id)) write();
            else if (!isPersonalRecord(duplicate) || duplicate.kind !== 'highlight') fail(new Error('The saved highlight has an unrecognized format. Nothing was changed.'));
            else if (revision === null) value = highlight.reuse(duplicate);
            else fail(new Error('Another highlight already marks this passage. The original highlights were left unchanged.'));
          };
        } else {
          write();
        }
      };
      transaction.oncomplete = () => resolve(value);
      transaction.onabort = () => reject(failure ?? transaction.error ?? new Error('Browser storage did not complete the write.'));
      transaction.onerror = () => { failure ??= transaction.error ?? new Error('Cannot write browser storage.'); };
    });
    this.notify(true);
    return result;
  }

  async save<T extends PersonalRecord>(record: T, expectedRevision: number | null): Promise<T> {
    if (!isPersonalRecord(record)) throw new Error('Cannot save an invalid personal record.');
    return this.mutate(record.id, expectedRevision, (store, revision) => {
      const saved = { ...record, revision, updatedAt: new Date().toISOString() };
      store.put(saved);
      return saved;
    }, record.kind === 'highlight' ? { record, reuse: (existing) => ({ ...record, ...existing }) } : undefined);
  }

  async remove(id: string, expectedRevision: number): Promise<void> {
    await this.mutate(id, expectedRevision, (store) => { store.delete(id); });
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private notify(broadcast: boolean) {
    for (const listener of this.listeners) listener();
    if (broadcast) this.channel?.postMessage('changed');
  }
}

let personalStore: PersonalStore | undefined;

export function getPersonalStore(): PersonalStore {
  return personalStore ??= new RoutedPersonalStore(() => new IndexedDbPersonalStore());
}

export function newRecordId(kind: PersonalRecord['kind']): string {
  return `${kind}:${crypto.randomUUID()}`;
}

export function personalRecordUrl(record: NoteRecord | DocumentRecord | HighlightRecord | BoardRecord): string {
  if (record.kind === 'board') return `/whiteboard/#${encodeURIComponent(record.id)}`;
  if (record.kind === 'document') return `/self/#${encodeURIComponent(record.id)}`;
  const url = new URL(record.resource, 'https://notebook.invalid');
  url.searchParams.set(record.kind === 'highlight' ? 'annotation' : 'note', record.id);
  return `${url.pathname}${url.search}${url.hash}`;
}
