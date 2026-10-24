import { afterAll, beforeAll, beforeEach, expect, test } from 'bun:test';
import { MongoMemoryReplSet } from 'mongodb-memory-server';
import { MongoClient, type Db } from 'mongodb';
import { betterAuth } from 'better-auth';
import { testUtils } from 'better-auth/plugins';
import { createContext } from 'astro/middleware';
import { createAuth } from '../src/server/auth';
import { cloudConfig } from '../src/server/config';
import { cloudDatabase } from '../src/server/database';
import { MongoPersonalStore } from '../src/server/personal-store';
import { ALL as personal } from '../src/pages/api/personal';
import { GET as account } from '../src/pages/api/account';
import { emptyBoardPage } from '../src/lib/board-model';

let replica: MongoMemoryReplSet;
let client: MongoClient;
let db: Db;
let owner: { id: string; headers: Headers };
let other: { id: string; headers: Headers };
const origin = 'http://localhost:4322';

beforeAll(async () => {
  replica = await MongoMemoryReplSet.create({ binary: { version: '8.0.17' }, replSet: { count: 1 } });
  client = await new MongoClient(replica.getUri()).connect();
  db = client.db('engg_md_test');
  Object.assign(process.env, {
    CLOUD_SYNC_ENABLED: 'true', BETTER_AUTH_URL: origin,
    BETTER_AUTH_SECRET: 'test-only-not-a-production-secret-0123456789',
    MONGODB_URI: replica.getUri(), MONGODB_DATABASE: 'engg_md_test',
    GOOGLE_CLIENT_ID: 'test-only.apps.googleusercontent.com', GOOGLE_CLIENT_SECRET: 'test-only',
  });
  const config = cloudConfig()!;
  const production = createAuth(config, db, client);
  const auth = betterAuth({ ...production.options, plugins: [testUtils()] });
  const helpers = (await auth.$context).test;
  const first = await helpers.saveUser(helpers.createUser({ email: 'first@example.test', name: 'First reader', emailVerified: true }));
  const second = await helpers.saveUser(helpers.createUser({ email: 'second@example.test', name: 'Second reader', emailVerified: true }));
  owner = { id: first.id, headers: await helpers.getAuthHeaders({ userId: first.id }) };
  other = { id: second.id, headers: await helpers.getAuthHeaders({ userId: second.id }) };
}, 300_000);

beforeEach(async () => {
  await Promise.all(['personalRecords', 'personalRevisions', 'personalWriteWindows'].map((name) => db.collection(name).deleteMany({})));
});

afterAll(async () => {
  if (client) {
    const config = cloudConfig();
    if (config) await (await cloudDatabase(config)).client.close();
    await client.close();
  }
  await replica?.stop();
});

function documentRecord(id = 'document:one') {
  return { id, kind: 'document' as const, resource: '/self/', revision: 0, updatedAt: new Date().toISOString(), title: 'Private idea', markdown: 'Only my account should see this.' };
}
async function request(method: string, body?: unknown, user = owner, extra: Record<string, string> = {}) {
  const headers = new Headers(user.headers);
  headers.set('x-notebook-account', user.id);
  headers.set('origin', origin);
  if (body !== undefined) headers.set('content-type', 'application/json');
  for (const [name, value] of Object.entries(extra)) headers.set(name, value);
  return personal(createContext({
    request: new Request(`${origin}/api/personal`, { method, headers, ...(body !== undefined ? { body: JSON.stringify(body) } : {}) }),
    defaultLocale: 'en', locals: {},
  }));
}

test('private APIs require a real session and bind requests to the signed-in account', async () => {
  const anonymous = await request('GET', undefined, { id: owner.id, headers: new Headers() });
  expect(anonymous.status).toBe(401);
  const wrongAccount = await request('GET', undefined, owner, { 'x-notebook-account': other.id });
  expect(wrongAccount.status).toBe(409);
  const response = await account(createContext({ request: new Request(`${origin}/api/account`, { headers: owner.headers }), defaultLocale: 'en', locals: {} }));
  expect((await response.json()).user.id).toBe(owner.id);
  expect(response.headers.get('cache-control')).toContain('no-store');
});

test('records are account-isolated and cross-origin writes cannot mutate them', async () => {
  const saved = await request('POST', { record: { ...documentRecord(), ownerId: other.id }, expectedRevision: null });
  expect(saved.status).toBe(200);
  const record = (await saved.json()).record;
  expect(record.ownerId).toBeUndefined();
  expect((await (await request('GET', undefined, other)).json()).records).toHaveLength(0);
  expect((await request('DELETE', { id: record.id, expectedRevision: record.revision }, other)).status).toBe(409);
  expect((await request('POST', { record: { ...record, markdown: 'Forged' }, expectedRevision: record.revision }, owner, { origin: 'https://attacker.example' })).status).toBe(403);
  expect((await (await request('GET')).json()).records[0].markdown).toBe(documentRecord().markdown);
});

test('stale updates and delete/restore ABA cannot overwrite a newer cloud record', async () => {
  const first = (await (await request('POST', { record: documentRecord(), expectedRevision: null })).json()).record;
  expect((await request('DELETE', { id: first.id, expectedRevision: first.revision })).status).toBe(200);
  const restored = (await (await request('POST', { record: first, expectedRevision: null })).json()).record;
  expect(restored.revision).toBeGreaterThan(first.revision);
  const stale = await request('POST', { record: { ...first, markdown: 'Stale write' }, expectedRevision: first.revision });
  expect(stale.status).toBe(409);
  expect((await stale.json()).code).toBe('REVISION_CONFLICT');
});

test('concurrent highlight creation is unique per owner and passage', async () => {
  const exact = 'A unique passage';
  const anchor = { exact, prefix: '', suffix: '', start: 10, end: 10 + exact.length };
  const base = { ...documentRecord(), kind: 'highlight', resource: '/terms/tcp/', anchor };
  const results = await Promise.all(['a', 'b'].map((id) => request('POST', { record: { ...base, id: `highlight:${id}` }, expectedRevision: null })));
  expect(results.map((result) => result.status)).toEqual([200, 200]);
  const saved = await Promise.all(results.map((result) => result.json()));
  expect(saved[0].record.id).toBe(saved[1].record.id);
  expect((await (await request('GET')).json()).records).toHaveLength(1);
  expect((await request('POST', { record: { ...base, id: 'highlight:other-user' }, expectedRevision: null }, other)).status).toBe(200);
  expect((await request('POST', { record: { ...base, id: 'highlight:other-position', anchor: { ...anchor, start: 100, end: 100 + exact.length } }, expectedRevision: null })).status).toBe(200);
  expect((await (await request('GET')).json()).records).toHaveLength(2);
});

test('invalid records and oversized payloads fail explicitly', async () => {
  expect((await request('POST', { record: { ...documentRecord(), kind: 'unknown' }, expectedRevision: null })).status).toBe(400);
  expect((await request('POST', { record: documentRecord(), expectedRevision: -1 })).status).toBe(400);
  expect((await request('POST', { record: { ...documentRecord(), markdown: 'x'.repeat(270_000) }, expectedRevision: null })).status).toBe(413);
  expect((await (await request('GET')).json()).records).toHaveLength(0);
});

test('whiteboards persist above the note limit with owner isolation and stale-write protection', async () => {
  const page = emptyBoardPage();
  const scene = JSON.parse(page.scene);
  scene.elements = [{ id: 'architecture', type: 'text', x: 0, y: 0, width: 300, height: 100, text: 'x'.repeat(280_000) }];
  page.scene = JSON.stringify(scene);
  const board = { ...documentRecord('board:architecture'), kind: 'board', resource: '/whiteboard/', pages: [page], ownerId: other.id };
  const created = await request('POST', { record: board, expectedRevision: null });
  expect(created.status).toBe(200);
  const saved = (await created.json()).record;
  expect(saved.markdown).toBeUndefined();
  expect(saved.ownerId).toBeUndefined();
  expect((await (await request('GET')).json()).records[0].pages).toEqual([page]);
  expect((await (await request('GET', undefined, other)).json()).records).toHaveLength(0);
  const updated = await request('POST', { record: { ...saved, title: 'Revised architecture' }, expectedRevision: saved.revision });
  expect(updated.status).toBe(200);
  expect((await request('POST', { record: saved, expectedRevision: saved.revision })).status).toBe(409);
  expect((await request('POST', { record: { ...saved, id: 'board:invalid', pages: [page, page] }, expectedRevision: null })).status).toBe(400);
});

test('pagination includes only the owner’s records without dropping the last page', async () => {
  const store = new MongoPersonalStore(db);
  for (let index = 0; index < 51; index++) await store.save(owner.id, documentRecord(`document:${String(index).padStart(3, '0')}`), null);
  await store.save(other.id, documentRecord('document:hidden'), null);
  const first = await store.listPage(owner.id);
  expect(first.records).toHaveLength(50);
  const second = await store.listPage(owner.id, first.nextCursor!);
  expect(second.records).toHaveLength(1);
  expect(second.nextCursor).toBeNull();
});

test('Google OAuth starts through Better Auth and rejects untrusted origins', async () => {
  const auth = createAuth(cloudConfig()!, db, client);
  const response = await auth.handler(new Request(`${origin}/api/auth/sign-in/social`, {
    method: 'POST', headers: { 'content-type': 'application/json', origin },
    body: JSON.stringify({ provider: 'google', callbackURL: `${origin}/self/` }),
  }));
  expect(response.status).toBe(200);
  const result = await response.json();
  expect(new URL(result.url).hostname).toBe('accounts.google.com');
  expect(new URL(result.url).searchParams.get('redirect_uri')).toBe(`${origin}/api/auth/callback/google`);
  expect(response.headers.get('set-cookie')).toContain('HttpOnly');
  const forgedHeaders = new Headers(owner.headers);
  forgedHeaders.set('content-type', 'application/json');
  forgedHeaders.set('origin', 'https://attacker.example');
  const forged = await auth.handler(new Request(`${origin}/api/auth/sign-out`, {
    method: 'POST', headers: forgedHeaders, body: '{}',
  }));
  expect(forged.status).toBe(403);
});
