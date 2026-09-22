import { Hono } from 'hono';
import { Bindings } from '../types';

export const subtitleRouter = new Hono<{ Bindings: Bindings }>();

const SUBSOURCE_BASE = 'https://api.subsource.net/v1';

/**
 * POST /api/v1/subtitles/search
 * Proxies search requests to SubSource API, masking client IPs and bypassing ISP blocks.
 */
subtitleRouter.post('/search', async (c) => {
  const body = await c.req.json().catch(() => ({}));
  const query = body.query;
  if (!query) {
    return c.json({ error: 'Query parameter required' }, 400);
  }

  try {
    const resp = await fetch(`${SUBSOURCE_BASE}/movie/search`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36',
      },
      body: JSON.stringify({
        query: query,
        limit: body.limit || 6,
      }),
    });

    const data = await resp.json();
    return c.json(data);
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Subtitle search error';
    return c.json({ error: msg }, 502);
  }
});

/**
 * POST /api/v1/subtitles/subtitles
 * Fetches subtitle list for a discovered movie/show link.
 */
subtitleRouter.post('/subtitles', async (c) => {
  const body = await c.req.json().catch(() => ({}));
  const movieLink = body.movie;
  if (!movieLink) {
    return c.json({ error: 'Movie link required' }, 400);
  }

  try {
    const resp = await fetch(`${SUBSOURCE_BASE}/subtitles`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36',
      },
      body: JSON.stringify({
        movie: movieLink,
        lang: body.lang,
        season: body.season,
        episode: body.episode,
      }),
    });

    const data = await resp.json();
    return c.json(data);
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Subtitle list error';
    return c.json({ error: msg }, 502);
  }
});

/**
 * GET /api/v1/subtitles/download/:link
 * Proxies subtitle download requests.
 */
subtitleRouter.get('/download/:link', async (c) => {
  const link = c.req.param('link');
  if (!link) {
    return c.json({ error: 'Link required' }, 400);
  }

  try {
    // 1. Get download token metadata
    const metaResp = await fetch(`${SUBSOURCE_BASE}/subtitle/${link}`, {
      method: 'GET',
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36',
      },
    });

    if (!metaResp.ok) {
      return c.json({ error: 'Failed to retrieve subtitle token' }, metaResp.status as any);
    }

    const metaData: any = await metaResp.json();
    const subObj = metaData?.sub;
    const downloadToken = subObj?.downloadToken;

    if (!downloadToken) {
      return c.json({ error: 'No download token found' }, 404);
    }

    // 2. Download raw file content
    const dlResp = await fetch(`${SUBSOURCE_BASE}/subtitle/download/${downloadToken}`, {
      method: 'GET',
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36',
      },
    });

    if (!dlResp.ok) {
      return c.json({ error: 'Failed to download subtitle file' }, dlResp.status as any);
    }

    const fileBytes = await dlResp.arrayBuffer();
    return new Response(fileBytes, {
      headers: {
        'Content-Type': dlResp.headers.get('Content-Type') || 'application/octet-stream',
        'Cache-Control': 'public, max-age=86400',
      },
    });
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Download proxy error';
    return c.json({ error: msg }, 502);
  }
});
