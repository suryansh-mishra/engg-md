import type { APIRoute } from 'astro';
import { knowledgeGraph } from '../data/knowledge-graph';

export const prerender = true;
export const GET: APIRoute = () => new Response(JSON.stringify(knowledgeGraph), {
  headers: { 'Content-Type': 'application/json; charset=utf-8' },
});
