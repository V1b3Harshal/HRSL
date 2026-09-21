import { Hono } from 'hono';
import { Bindings } from '../types';
import { AuraCinemaService } from '../providers/auracinema';
import { D1KVAdapter } from '../db/d1kv';

const ADULT_REGEX =
  /\b(18\s*\+|18\s*plus|xxx|porn\w*|erotic\w*|erotica|jav|hentai|nsfw|ullu|kooku|primeplay|rabbit\s*movies|fliz|hot\s*shots|hot\s*web\s*series|hot\s*web|hot\s*romance|erotic\s*romance|adult\s*romance|chikooflix|desipapa|boon|neonx|uncensored\s*(?:adult|video|episodes?|clip|movie|scenes?)|uncensored|desi\s*bhabhi|bhabhi|aunty|savita\s*bhabhi|sexy?\s*(?:video|clip|scene|movie)?|hot\s*scenes?|bold\s*scenes?|unrated\s*(?:version|edition|scenes?)|mms|webcam|nude|naked|strip\s*(?:club|show|tease)?|escort|call\s*girl|gupchup|hunters|cinemadaddi|mangoflix|besharams|redprime|moodfresh|hitprime)\b/i;

export const feedRouter = new Hono<{ Bindings: Bindings }>();

feedRouter.get('/search', async (c) => {
  const q = c.req.query('q')?.trim();
  const page = parseInt(c.req.query('page') || '1', 10);
  if (!q) return c.json({ error: 'Query parameter "q" is required' }, 400);

  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const aura = new AuraCinemaService(undefined, d1kv, c.env.STREAM_CACHE);
  try {
    const results = await aura.search(q, page);
    const sanitized = results.filter((item) => !ADULT_REGEX.test(item.title));
    return c.json({ data: sanitized });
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
  const aura = new AuraCinemaService(undefined, d1kv, c.env.STREAM_CACHE);

  try {
    const details = await aura.getDetails(id);
    return c.json({ data: details });
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Fetch details failed';
    return c.json({ error: msg }, 502);
  }
});
