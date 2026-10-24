import { RevisionConflict } from '../lib/personal-model';

export class HttpError extends Error {
  constructor(public status: number, message: string) { super(message); }
}

export function json(value: unknown, status = 200) {
  return new Response(JSON.stringify(value), {
    status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'private, no-store', 'Vary': 'Cookie', 'X-Content-Type-Options': 'nosniff' },
  });
}

export async function handleApi(action: () => Promise<Response>) {
  try { return await action(); }
  catch (error) {
    if (error instanceof RevisionConflict) return json({ error: error.message, code: 'REVISION_CONFLICT' }, 409);
    if (error instanceof HttpError) return json({ error: error.message }, error.status);
    console.error('Cloud notebook request failed.', { type: error instanceof Error ? error.name : 'UnknownError' });
    return json({ error: 'Cloud storage is unavailable. Your saved data has not been replaced. Please retry.' }, 503);
  }
}

export async function readJson(request: Request, limit = 262_144): Promise<unknown> {
  if (!request.headers.get('content-type')?.toLowerCase().startsWith('application/json')) throw new HttpError(415, 'Send JSON data.');
  const reader = request.body?.getReader();
  if (!reader) throw new HttpError(400, 'A JSON body is required.');
  const chunks: Uint8Array[] = [];
  let size = 0;
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    size += value.length;
    if (size > limit) { await reader.cancel(); throw new HttpError(413, `A saved item must fit within ${Math.floor(limit / 1024)} KiB, including its JSON metadata.`); }
    chunks.push(value);
  }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.length; }
  try { return JSON.parse(new TextDecoder().decode(bytes)); }
  catch (error) {
    if (error instanceof SyntaxError) throw new HttpError(400, 'The request contains invalid JSON.');
    throw error;
  }
}
