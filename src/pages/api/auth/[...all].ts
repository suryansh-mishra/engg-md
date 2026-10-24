import type { APIRoute } from 'astro';
import { getAuth } from '../../../server/auth';
import { cloudConfig } from '../../../server/config';
import { handleApi, HttpError } from '../../../server/http';
export const prerender = false;
export const ALL: APIRoute = ({ request }) => handleApi(async () => {
  if (!cloudConfig()) throw new HttpError(503, 'Google login is not configured yet. Browser-local tools remain available.');
  const response = await (await getAuth()).handler(request);
  response.headers.set('Cache-Control', 'private, no-store');
  return response;
});
