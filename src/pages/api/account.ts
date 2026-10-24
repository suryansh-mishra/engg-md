import type { APIRoute } from 'astro';
import { cloudConfig } from '../../server/config';
import { getAuth } from '../../server/auth';
import { handleApi, json } from '../../server/http';
export const prerender = false;
export const GET: APIRoute = ({ request }) => handleApi(async () => {
  if (!cloudConfig()) return json({ enabled: false, user: null });
  const session = await (await getAuth()).api.getSession({ headers: request.headers });
  return json({
    enabled: true,
    user: session ? { id: session.user.id, name: session.user.name, email: session.user.email } : null,
  });
});
