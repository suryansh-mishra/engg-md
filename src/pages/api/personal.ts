import type { APIRoute } from 'astro';
import { getAuth } from '../../server/auth';
import { cloudConfig } from '../../server/config';
import { cloudDatabase } from '../../server/database';
import { handleApi, HttpError, json, readJson } from '../../server/http';
import { MongoPersonalStore, parseRecord } from '../../server/personal-store';
import { object } from '../../lib/board-model';
export const prerender = false;
let storage: Promise<MongoPersonalStore> | undefined;

export const ALL: APIRoute = ({ request, url }) => handleApi(async () => {
  const config = cloudConfig();
  if (!config) throw new HttpError(503, 'Cloud storage is not configured.');
  const session = await (await getAuth()).api.getSession({ headers: request.headers });
  if (!session) throw new HttpError(401, 'Sign in again to access your cloud notebook. No browser-local copy has been substituted.');
  const ownerId = session.user.id;
  if (request.headers.get('x-notebook-account') !== ownerId) throw new HttpError(409, 'The signed-in account changed. Reload this page before saving.');
  if (!['GET', 'POST', 'DELETE'].includes(request.method)) throw new HttpError(405, 'This method is not supported.');
  if (request.method !== 'GET' && request.headers.get('origin') !== config.origin) throw new HttpError(403, 'Cross-origin writes are not permitted.');
  storage ??= cloudDatabase(config).then(({ db }) => new MongoPersonalStore(db).ready())
    .catch((error: unknown) => { storage = undefined; throw error; });
  const store = await storage;
  if (request.method === 'GET') {
    const cursor = url.searchParams.get('cursor') || '';
    if (cursor.length > 512) throw new HttpError(400, 'Invalid pagination cursor.');
    return json(await store.listPage(ownerId, cursor));
  }
  const body = await readJson(request, request.method === 'POST' ? 2_100_000 : 262_144);
  if (!(object(body) && object(body.record) && body.record.kind === 'board')
    && new TextEncoder().encode(JSON.stringify(body)).length > 262_144) {
    throw new HttpError(413, 'A saved item must fit within 256 KiB, including its JSON metadata.');
  }
  if (!body || typeof body !== 'object' || !('expectedRevision' in body)
    || (body.expectedRevision !== null && (!Number.isSafeInteger(body.expectedRevision) || Number(body.expectedRevision) < 1))) {
    throw new HttpError(400, 'A valid expected revision is required.');
  }
  const expectedRevision = body.expectedRevision === null ? null : Number(body.expectedRevision);
  await store.allowWrite(ownerId);
  if (request.method === 'POST') {
    if (!('record' in body)) throw new HttpError(400, 'A saved item is required.');
    const record = parseRecord(body.record);
    return json({ record: await store.save(ownerId, record, expectedRevision) });
  }
  if (!('id' in body) || typeof body.id !== 'string' || !body.id || body.id.length > 512 || expectedRevision === null) throw new HttpError(400, 'A saved item ID and revision are required.');
  await store.remove(ownerId, body.id, expectedRevision);
  return json({ removed: true });
});
