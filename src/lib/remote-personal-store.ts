import { getAccountState, type AccountUser } from './account';
import { isPersonalRecord, RevisionConflict, type PersonalRecord, type PersonalStore } from './personal-model';

export class RemotePersonalStore implements PersonalStore {
  private listeners = new Set<() => void>();
  private channel = typeof BroadcastChannel === 'function' ? new BroadcastChannel('engg-md-cloud-records') : undefined;
  constructor(private user: AccountUser) {
    if (this.channel) this.channel.onmessage = (event: MessageEvent<unknown>) => { if (event.data === user.id) this.notify(false); };
    window.addEventListener('focus', () => this.notify(false));
  }
  private async request(method: string, body?: unknown, cursor?: string) {
    const response = await fetch(`/api/personal${cursor ? `?cursor=${encodeURIComponent(cursor)}` : ''}`, {
      method, credentials: 'same-origin', cache: 'no-store',
      headers: { 'x-notebook-account': this.user.id, ...(body ? { 'Content-Type': 'application/json' } : {}) },
      ...(body ? { body: JSON.stringify(body) } : {}),
    });
    const value: unknown = await response.json();
    if (!response.ok) {
      if (value && typeof value === 'object' && 'code' in value && value.code === 'REVISION_CONFLICT') throw new RevisionConflict();
      throw new Error(value && typeof value === 'object' && 'error' in value && typeof value.error === 'string' ? value.error : 'Cloud storage could not complete the request.');
    }
    return value;
  }
  async list(): Promise<PersonalRecord[]> {
    const records: PersonalRecord[] = [];
    const cursors = new Set<string>();
    let cursor: string | undefined;
    do {
      const value = await this.request('GET', undefined, cursor);
      if (!value || typeof value !== 'object' || !('records' in value) || !Array.isArray(value.records) || !value.records.every(isPersonalRecord)
        || !('nextCursor' in value) || (value.nextCursor !== null && typeof value.nextCursor !== 'string')) throw new Error('Cloud storage returned invalid notebook data.');
      records.push(...value.records);
      cursor = value.nextCursor ?? undefined;
      if (cursor && cursors.has(cursor)) throw new Error('Cloud storage returned an invalid pagination cursor.');
      if (cursor) cursors.add(cursor);
    } while (cursor);
    if (new Set(records.map((record) => record.id)).size !== records.length) throw new Error('Cloud storage returned duplicate notebook IDs.');
    return records;
  }
  async save<T extends PersonalRecord>(record: T, expectedRevision: number | null): Promise<T> {
    const value = await this.request('POST', { record, expectedRevision });
    if (!value || typeof value !== 'object' || !('record' in value) || !isPersonalRecord(value.record) || value.record.kind !== record.kind) throw new Error('Cloud storage did not confirm the saved item.');
    this.notify(true);
    return { ...record, ...value.record };
  }
  async remove(id: string, expectedRevision: number) {
    const value = await this.request('DELETE', { id, expectedRevision });
    if (!value || typeof value !== 'object' || !('removed' in value) || value.removed !== true) throw new Error('Cloud storage did not confirm the deletion.');
    this.notify(true);
  }
  subscribe(listener: () => void) { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; }
  private notify(broadcast: boolean) {
    for (const listener of this.listeners) listener();
    if (broadcast) this.channel?.postMessage(this.user.id);
  }
}

export class RoutedPersonalStore implements PersonalStore {
  private listeners = new Set<() => void>();
  private selected: Promise<PersonalStore> | undefined;
  constructor(private local: () => PersonalStore) {}
  private resolve() {
    return this.selected ??= getAccountState().then(({ user }) => {
      const store = user ? new RemotePersonalStore(user) : this.local();
      store.subscribe(() => { for (const listener of this.listeners) listener(); });
      return store;
    });
  }
  async list() { return (await this.resolve()).list(); }
  async save<T extends PersonalRecord>(record: T, revision: number | null) { return (await this.resolve()).save(record, revision); }
  async remove(id: string, revision: number) { return (await this.resolve()).remove(id, revision); }
  subscribe(listener: () => void) { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; }
}
