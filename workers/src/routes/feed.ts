import { Hono } from 'hono';
import { Bindings } from '../types';
import { MovieBoxService } from '../providers/moviebox';
import { D1KVAdapter } from '../db/d1kv';

export const feedRouter = new Hono<{ Bindings: Bindings }>();

feedRouter.get('/search', async (c) => {
  const q = c.req.query('q')?.trim();
  const page = parseInt(c.req.query('page') || '1', 10);

  if (!q) {
    return c.json({ error: 'Query parameter "q" is required' }, 400);
  }

  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const movieBox = new MovieBoxService(undefined, d1kv, c.env.STREAM_CACHE);

  try {
    const results = await movieBox.search(q, page);
    return c.json({ data: results });
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Search failed';
    return c.json({ error: msg }, 502);
  }
});

feedRouter.get('/details/:id', async (c) => {
  const id = c.req.param('id');
  if (!id) {
    return c.json({ error: 'Subject id is required' }, 400);
  }

  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const movieBox = new MovieBoxService(undefined, d1kv, c.env.STREAM_CACHE);

  try {
    const details = await movieBox.getDetails(id);
    return c.json({ data: details });
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Fetch details failed';
    return c.json({ error: msg }, 502);
  }
});
