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
/**
 * Checks whether cached streams are valid and unexpired.
 * For NetMirror / CNCVerse URLs, extracts epoch timestamp from `in=` parameter.
 * If within 120s of expiring or already expired, returns false.
 */
function areStreamsUnexpired(streams: StreamResult[]): boolean {
  if (!streams || streams.length === 0) return false;
  const nowSec = Math.floor(Date.now() / 1000);

  for (const s of streams) {
    if (!s.url) return false;
    const match = /(?:in=|%3A%3A)(\d{10})(?:%3A%3A|::)/i.exec(s.url) || /::(\d{10})::/i.exec(s.url);
    if (match && match[1]) {
      const epochSec = parseInt(match[1], 10);
      if (nowSec >= epochSec - 120) {
        return false;
      }
    }
  }
  return true;
}

/**
 * Calculates safety-bounded TTL based on token epoch.
 */
function calculateStreamTtl(streams: StreamResult[], defaultTtl = 7200): number {
  const nowSec = Math.floor(Date.now() / 1000);
  let minTtl = defaultTtl;

  for (const s of streams) {
    const match = /(?:in=|%3A%3A)(\d{10})(?:%3A%3A|::)/i.exec(s.url) || /::(\d{10})::/i.exec(s.url);
    if (match && match[1]) {
      const epochSec = parseInt(match[1], 10);
      const remainingSec = epochSec - nowSec - 180; // 3-minute safety buffer
      if (remainingSec > 60 && remainingSec < minTtl) {
        minTtl = remainingSec;
      }
    }
  }
  return Math.max(60, minTtl);
}


streamRouter.post('/resolve', async (c) => {
  const body = await c.req.json<StreamResolveRequest>().catch(() => null);
  if (!body || !body.id) {
    return c.json({ error: 'Missing required field: id' }, 400);
  }
  let rawId = (body.id || '').trim();
  let cleanId = rawId;
  let parsedTitle = body.title;

  if (rawId.startsWith('{')) {
    try {
      const parsed = JSON.parse(rawId) as { id?: string; title?: string; t?: string };
      if (parsed.id) cleanId = String(parsed.id).trim();
      if (!parsedTitle) parsedTitle = parsed.title || parsed.t;
    } catch {
      const match = /"id"\s*:\s*["']?([^"'}]+)["']?/.exec(rawId);
      if (match) cleanId = match[1].trim();
    }
  }
  if (cleanId.includes('|')) {
    cleanId = cleanId.split('|')[0].trim();
  }

  const { provider, season, episode } = body;
  const providerId = normalizeProviderId(provider);
  const cacheKey = `stream:${providerId}:${cleanId}:${season ?? 0}:${episode ?? 0}`;
  const startTime = Date.now();
  // 1. Check L1 Memory & L2 D1 Database Cache
  if (c.env.DB) {
    const d1StreamStore = new D1StreamStore(c.env.DB);
    const cached = await d1StreamStore.getStream(cacheKey);
    if (cached && cached.length > 0) {
      if (areStreamsUnexpired(cached)) {
        c.header('X-Cache-Status', 'HIT');
        c.header('X-Cache-Backend', 'D1');
        c.header('X-Resolved-By', providerId);
        c.header('X-Resolution-Time-Ms', String(Date.now() - startTime));
        return c.json({ data: cached });
      }
      c.header('X-Cache-Status', 'STALE_EXPIRED');
    }
  } else if (c.env.STREAM_CACHE) {
    try {
      const cached = await c.env.STREAM_CACHE.get(cacheKey, 'json');
      if (cached && Array.isArray(cached) && cached.length > 0) {
        if (areStreamsUnexpired(cached as StreamResult[])) {
          c.header('X-Cache-Status', 'HIT');
          c.header('X-Cache-Backend', 'KV');
          c.header('X-Resolved-By', providerId);
          c.header('X-Resolution-Time-Ms', String(Date.now() - startTime));
          return c.json({ data: cached as StreamResult[] });
        }
        c.header('X-Cache-Status', 'STALE_EXPIRED');
      }
    } catch {}
  }

  // 2. Cache Miss: Resolve upstream proxy pool
  let streams: StreamResult[] = [];
  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;

  try {
    if (providerId === 'auracinema') {
      const aura = new AuraCinemaService(undefined, d1kv, c.env.STREAM_CACHE);
      let cleanSubjectId = cleanId;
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
      streams = await cnc.resolveStreams(cleanId, parsedTitle || 'Movie', season ?? 0, episode ?? 0, ott);
    } else if (providerId === 'piratexplay' || providerId === 'kitsuneanime') {
      const px = new PiratexplayService(d1kv, c.env.STREAM_CACHE);
      streams = await px.resolveStreams(cleanId);
    } else if (providerId === '4khdhub' || providerId === 'onyx4k') {
      const uhd = new FourKHDHubService(d1kv, c.env.STREAM_CACHE);
      streams = await uhd.resolveStreams(cleanId);
    } else {
      return c.json({ error: `Provider '${provider}' not supported on direct edge resolver` }, 400);
    }
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Stream resolution error';
    return c.json({ error: msg }, 502);
  }
  if (streams.length === 0) {
    return c.json({ error: 'No streamable links found for title' }, 404);
  }

  // 3. Save to D1 / KV with safety-bounded TTL
  const calculatedTtl = calculateStreamTtl(streams, 7200);
  if (c.env.DB) {
    const d1StreamStore = new D1StreamStore(c.env.DB);
    await d1StreamStore.putStream(
      cacheKey,
      providerId,
      cleanId,
      season ?? 0,
      episode ?? 0,
      streams,
      calculatedTtl
    );
  } else if (c.env.STREAM_CACHE) {
    try {
      await c.env.STREAM_CACHE.put(cacheKey, JSON.stringify(streams), {
        expirationTtl: calculatedTtl
      });
    } catch {}
  }

  c.header('X-Cache-Status', c.res.headers.get('X-Cache-Status') || 'MISS');
  c.header('X-Resolved-By', providerId);
  c.header('X-Resolution-Time-Ms', String(Date.now() - startTime));
  c.header('X-Stream-Ttl', String(calculatedTtl));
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

  let rawSeedId = (body.id || '').trim();
  let cleanSeedId = rawSeedId;
  if (rawSeedId.startsWith('{')) {
    try {
      const parsed = JSON.parse(rawSeedId) as { id?: string | number };
      if (parsed.id) cleanSeedId = String(parsed.id).trim();
    } catch {
      const match = /"id"\s*:\s*["']?([^"'}]+)["']?/.exec(rawSeedId);
      if (match) cleanSeedId = match[1].trim();
    }
  }
  if (cleanSeedId.includes('|')) {
    cleanSeedId = cleanSeedId.split('|')[0].trim();
  }

  const providerId = normalizeProviderId(body.provider);
  const cacheKey = `stream:${providerId}:${cleanSeedId}:${body.season ?? 0}:${body.episode ?? 0}`;

  let payload: StreamResult[];
  if (Array.isArray(body.streams) && body.streams.length > 0) {
    payload = body.streams;
  } else {
    payload = [
      {
        url: body.streamUrl!,
        isM3u8: true,
        headers: body.headers || {
          Referer: 'https://net52.cc/',
          'User-Agent':
            'Mozilla/5.0 (Linux; Android 13; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36'
        }
      }
    ];
  }

  const ttl = calculateStreamTtl(payload, 7200);

  if (c.env.DB) {
    const d1StreamStore = new D1StreamStore(c.env.DB);
    await d1StreamStore.putStream(
      cacheKey,
      providerId,
      cleanSeedId,
      body.season ?? 0,
      body.episode ?? 0,
      payload,
      ttl
    );
  } else if (c.env.STREAM_CACHE) {
    try {
      await c.env.STREAM_CACHE.put(cacheKey, JSON.stringify(payload), {
        expirationTtl: ttl,
      });
    } catch {}
  }

  return c.json({ success: true, ttl, cacheKey, backend: c.env.DB ? 'D1' : 'KV' });
});
