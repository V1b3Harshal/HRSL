import { Hono } from 'hono';
import { Bindings, StreamResult, normalizeProviderId, resolveOttCode } from '../types';
import { AuraCinemaService } from '../providers/auracinema';
import { CNCVerseService } from '../providers/cncverse';
import { PiratexplayService } from '../providers/piratexplay';
import { FourKHDHubService } from '../providers/fourkhdhub';
import { D1StreamStore, D1KVAdapter } from '../db/d1kv';

export const streamRouter = new Hono<{ Bindings: Bindings }>();

const WORKER_AUTH_SECRET = 'hrsl_edge_auth_sec_2026_x9k2p7q!';

function timingSafeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  }
  return diff === 0;
}

async function verifyAppSignature(
  bodyText: string,
  timestampStr: string | undefined,
  sigHex: string | undefined
): Promise<boolean> {
  if (!timestampStr || !sigHex) return false;
  const ts = parseInt(timestampStr, 10);
  if (isNaN(ts) || Math.abs(Date.now() - ts) > 300_000) return false; // 5-minute replay window

  const payload = `${ts}\n${bodyText}`;
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(WORKER_AUTH_SECRET),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const signatureBytes = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(payload));
  const expectedHex = Array.from(new Uint8Array(signatureBytes))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
  return timingSafeEqual(expectedHex.toLowerCase(), sigHex.trim().toLowerCase());
}

interface StreamResolveRequest {
  provider: string;
  id: string;
  season?: number;
  episode?: number;
  title?: string;
  ott?: string;
}

streamRouter.post('/resolve', async (c) => {
  const body = await c.req.json<StreamResolveRequest>().catch(() => null);
  if (!body || !body.id) {
    return c.json({ error: 'Missing required field: id' }, 400);
  }

  const { provider, id, season, episode } = body;
  const providerId = normalizeProviderId(provider);
  const cacheKey = `stream:${providerId}:${id}:${season ?? 0}:${episode ?? 0}`;

  // 1. Check L1 Memory & L2 D1 Database Cache
  if (c.env.DB) {
    const d1StreamStore = new D1StreamStore(c.env.DB);
    const cached = await d1StreamStore.getStream(cacheKey);
    if (cached && cached.length > 0) {
      c.header('X-Cache-Status', 'HIT');
      c.header('X-Cache-Backend', 'D1');
      return c.json({ data: cached });
    }
  } else if (c.env.STREAM_CACHE) {
    try {
      const cached = await c.env.STREAM_CACHE.get(cacheKey, 'json');
      if (cached) {
        c.header('X-Cache-Status', 'HIT');
        c.header('X-Cache-Backend', 'KV');
        return c.json({ data: cached as StreamResult[] });
      }
    } catch {}
  }

  // 2. Cache Miss: Resolve upstream via proxy pool
  c.header('X-Cache-Status', 'MISS');
  let streams: StreamResult[] = [];
  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;

  try {
    if (providerId === 'auracinema') {
      const aura = new AuraCinemaService(undefined, d1kv, c.env.STREAM_CACHE);
      let cleanSubjectId = id.trim();
      if (cleanSubjectId.includes('/')) {
        cleanSubjectId = cleanSubjectId.substring(cleanSubjectId.lastIndexOf('/') + 1);
      }
      if (cleanSubjectId.includes('?')) {
        cleanSubjectId = cleanSubjectId.substring(0, cleanSubjectId.indexOf('?'));
      }
      if (cleanSubjectId.includes('|')) {
        cleanSubjectId = cleanSubjectId.split('|')[0];
      }
      if (cleanSubjectId.includes(',')) {
        cleanSubjectId = cleanSubjectId.split(',')[0];
      }
      streams = await aura.resolveStreams(cleanSubjectId, season ?? 0, episode ?? 0);
    } else if (providerId === 'cncverse' || providerId === 'cncverse_mobile') {
      const cnc = new CNCVerseService(undefined, d1kv, c.env.STREAM_CACHE);
      const ott = resolveOttCode(provider, body.ott);
      streams = await cnc.resolveStreams(id, body.title || 'Movie', season ?? 0, episode ?? 0, ott);
    } else if (providerId === 'piratexplay' || providerId === 'kitsuneanime') {
      const px = new PiratexplayService(d1kv, c.env.STREAM_CACHE);
      streams = await px.resolveStreams(id);
    } else if (providerId === '4khdhub' || providerId === 'onyx4k') {
      const uhd = new FourKHDHubService(d1kv, c.env.STREAM_CACHE);
      streams = await uhd.resolveStreams(id);
    } else {
      return c.json({ error: `Provider '${provider}' not supported on direct edge resolver` }, 400);
    }
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Stream resolution error';
    return c.json({ error: msg }, 502);
  }

  if (streams.length === 0) {
    return c.json({ error: 'No streamable links found for this title' }, 404);
  }

  // 3. Save to D1 (TTL: 2 hours = 7200s)
  if (c.env.DB) {
    const d1StreamStore = new D1StreamStore(c.env.DB);
    await d1StreamStore.putStream(
      cacheKey,
      providerId,
      id,
      season ?? 0,
      episode ?? 0,
      streams,
      7200
    );
  } else if (c.env.STREAM_CACHE) {
    try {
      await c.env.STREAM_CACHE.put(cacheKey, JSON.stringify(streams), {
        expirationTtl: 7200,
      });
    } catch {}
  }

  return c.json({ data: streams });
});

// Authenticated endpoint for the client to push/seed resolved stream URLs into the cache
streamRouter.post('/seed', async (c) => {
  const rawBody = await c.req.text();
  const timestamp = c.req.header('x-app-timestamp');
  const signature = c.req.header('x-app-signature');

  // Verify HMAC-SHA256 signature from native Rust core
  const isAuthorized = await verifyAppSignature(rawBody, timestamp, signature);
  if (!isAuthorized) {
    return c.json({ error: 'Unauthorized: Invalid app signature' }, 401);
  }

  let body: {
    provider: string;
    id: string;
    season?: number;
    episode?: number;
    streamUrl?: string;
    streams?: StreamResult[];
    headers?: Record<string, string>;
  };

  try {
    body = JSON.parse(rawBody);
  } catch {
    return c.json({ error: 'Malformed JSON payload' }, 400);
  }

  if (!body || !body.id || (!body.streamUrl && (!body.streams || body.streams.length === 0))) {
    return c.json({ error: 'Missing required fields: id, streamUrl or streams' }, 400);
  }

  const providerId = normalizeProviderId(body.provider);
  const cacheKey = `stream:${providerId}:${body.id}:${body.season ?? 0}:${body.episode ?? 0}`;

  // Parse epoch expiration from stream URL (e.g. ?in=...::1788859204::...)
  let ttl = 7200; // Default 2h fallback
  const firstUrl = body.streamUrl || (body.streams && body.streams[0]?.url) || '';
  const match = firstUrl.match(/::(\d{10})::/);
  if (match) {
    const epochSec = parseInt(match[1], 10);
    const nowSec = Math.floor(Date.now() / 1000);
    const diff = epochSec - nowSec - 300; // 5-minute safety margin
    if (diff > 60) {
      ttl = Math.min(diff, 10800); // Bound at 3 hours max
    }
  }

  let payload: StreamResult[];
  if (Array.isArray(body.streams) && body.streams.length > 0) {
    payload = body.streams;
  } else {
    payload = [
      {
        url: body.streamUrl!,
        isM3u8: true,
        headers: body.headers || {
          Referer: 'https://net52.cc',
          'User-Agent':
            'Mozilla/5.0 (Linux; Android 13; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36',
        },
      },
    ];
  }

  if (c.env.DB) {
    const d1StreamStore = new D1StreamStore(c.env.DB);
    await d1StreamStore.putStream(
      cacheKey,
      providerId,
      body.id,
      body.season ?? 0,
      body.episode ?? 0,
      payload,
      ttl
    );
  } else if (c.env.STREAM_CACHE) {
    await c.env.STREAM_CACHE.put(cacheKey, JSON.stringify(payload), {
      expirationTtl: ttl,
    });
  }

  return c.json({ success: true, ttl, cacheKey, backend: c.env.DB ? 'D1' : 'KV' });
});
