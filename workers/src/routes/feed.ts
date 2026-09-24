import { Hono } from 'hono';
import { Bindings, normalizeProviderId, resolveOttCode, MediaSearchResult } from '../types';
import { AuraCinemaService } from '../providers/auracinema';
import { CNCVerseService } from '../providers/cncverse';
import { PiratexplayService } from '../providers/piratexplay';
import { FourKHDHubService } from '../providers/fourkhdhub';
import { D1KVAdapter } from '../db/d1kv';
import { ProxyManager } from '../proxy/manager';

const ADULT_REGEX =
  /\b(18\s*\+|18\s*plus|xxx|porn\w*|erotic\w*|erotica|jav|hentai|nsfw|ullu|kooku|primeplay|rabbit\s*movies|fliz|hot\s*shots|hot\s*web\s*series|hot\s*web|hot\s*romance|erotic\s*romance|adult\s*romance|chikooflix|desipapa|boon|neonx|uncensored\s*(?:adult|video|episodes?|clip|movie|scenes?)|uncensored|desi\s*bhabhi|bhabhi|aunty|savita\s*bhabhi|sexy?\s*(?:video|clip|scene|movie)?|hot\s*scenes?|bold\s*scenes?|unrated\s*(?:version|edition|scenes?)|mms|webcam|nude|naked|strip\s*(?:club|show|tease)?|escort|call\s*girl|gupchup|hunters|cinemadaddi|mangoflix|besharams|redprime|moodfresh|hitprime)\b/i;

export const feedRouter = new Hono<{ Bindings: Bindings }>();

/**
 * Universal Search across Edge Providers
 * GET /search?q=<query>&provider=<provider>&page=<page>&ott=<ott>
 */
feedRouter.get('/search', async (c) => {
  const q = c.req.query('q')?.trim();
  const provider = c.req.query('provider')?.trim();
  const ott = c.req.query('ott')?.trim() || 'nf';
  const page = parseInt(c.req.query('page') || '1', 10);

  if (!q) {
    return c.json({ error: 'Query parameter "q" is required' }, 400);
  }

  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const providerId = provider ? normalizeProviderId(provider) : 'auracinema';

  try {
    let results: MediaSearchResult[] = [];

    if (providerId === 'cncverse' || providerId === 'cncverse_mobile') {
      const cnc = new CNCVerseService(undefined, d1kv, c.env.STREAM_CACHE);
      const resolvedOtt = resolveOttCode(provider, ott);
      results = await cnc.search(q, resolvedOtt);
    } else if (providerId === 'piratexplay' || providerId === 'kitsuneanime') {
      const px = new PiratexplayService(d1kv, c.env.STREAM_CACHE);
      results = await px.search(q, page);
    } else if (providerId === '4khdhub' || providerId === 'onyx4k') {
      const uhd = new FourKHDHubService(d1kv, c.env.STREAM_CACHE);
      results = await uhd.search(q);
    } else {
      const aura = new AuraCinemaService(undefined, d1kv, c.env.STREAM_CACHE);
      results = await aura.search(q, page);
    }

    const sanitized = results.filter((item) => !ADULT_REGEX.test(item.title));
    return c.json({ data: sanitized });
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Search failed';
    return c.json({ error: msg }, 502);
  }
});

/**
 * Universal Post / Details
 * GET /details/:id?provider=<provider>&ott=<ott>
 */
feedRouter.get('/details/:id', async (c) => {
  const id = c.req.param('id');
  const provider = c.req.query('provider')?.trim();
  const ott = c.req.query('ott')?.trim() || 'nf';

  if (!id) {
    return c.json({ error: 'Subject id is required' }, 400);
  }

  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const providerId = provider ? normalizeProviderId(provider) : 'auracinema';

  try {
    if (providerId === 'cncverse' || providerId === 'cncverse_mobile') {
      const cnc = new CNCVerseService(undefined, d1kv, c.env.STREAM_CACHE);
      const resolvedOtt = resolveOttCode(provider, ott);
      const details = await cnc.getDetails(id, resolvedOtt);
      return c.json({ data: details });
    } else if (providerId === 'piratexplay' || providerId === 'kitsuneanime') {
      const px = new PiratexplayService(d1kv, c.env.STREAM_CACHE);
      const details = await px.getDetails(id);
      return c.json({ data: details });
    } else if (providerId === '4khdhub' || providerId === 'onyx4k') {
      const uhd = new FourKHDHubService(d1kv, c.env.STREAM_CACHE);
      const details = await uhd.getDetails(id);
      return c.json({ data: details });
    } else {
      const aura = new AuraCinemaService(undefined, d1kv, c.env.STREAM_CACHE);
      const details = await aura.getDetails(id);
      return c.json({ data: details });
    }
  } catch (err: unknown) {
    const msg = err instanceof Error ? err.message : 'Fetch details failed';
    return c.json({ error: msg }, 502);
  }
});

/**
 * Cross-Provider Discovery
 * Concurrently discovers title matches across all edge providers without client DEX.
 * GET /discover?title=<title>&type=<movie|series>
 */
feedRouter.get('/discover', async (c) => {
  const title = c.req.query('title')?.trim();
  if (!title) {
    return c.json({ error: 'Parameter "title" is required' }, 400);
  }

  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;

  const aura = new AuraCinemaService(undefined, d1kv, c.env.STREAM_CACHE);
  const cnc = new CNCVerseService(undefined, d1kv, c.env.STREAM_CACHE);
  const px = new PiratexplayService(d1kv, c.env.STREAM_CACHE);
  const uhd = new FourKHDHubService(d1kv, c.env.STREAM_CACHE);

  const [rNf, rPv, rHs, rPx, rUhd, rAura] = await Promise.allSettled([
    cnc.search(title, 'nf'),
    cnc.search(title, 'pv'),
    cnc.search(title, 'hs'),
    px.search(title, 1),
    uhd.search(title),
    aura.search(title, 1),
  ]);

  const nfMatches = rNf.status === 'fulfilled' ? rNf.value.filter((x) => !ADULT_REGEX.test(x.title)) : [];
  const pvMatches = rPv.status === 'fulfilled' ? rPv.value.filter((x) => !ADULT_REGEX.test(x.title)) : [];
  const hsMatches = rHs.status === 'fulfilled' ? rHs.value.filter((x) => !ADULT_REGEX.test(x.title)) : [];
  const pxMatches = rPx.status === 'fulfilled' ? rPx.value.filter((x) => !ADULT_REGEX.test(x.title)) : [];
  const uhdMatches = rUhd.status === 'fulfilled' ? rUhd.value.filter((x) => !ADULT_REGEX.test(x.title)) : [];
  const auraMatches = rAura.status === 'fulfilled' ? rAura.value.filter((x) => !ADULT_REGEX.test(x.title)) : [];

  const output: Record<string, MediaSearchResult[]> = {
    netflixm: nfMatches,
    velvetm: nfMatches,
    primevideom: pvMatches,
    cobaltm: pvMatches,
    hotstarm: hsMatches,
    solarism: hsMatches,
    disneym: hsMatches,
    fablem: hsMatches,
    piratexplay: pxMatches,
    fourkhdhub: uhdMatches,
    auracinema: auraMatches,
  };

  return c.json({ data: output });
});

feedRouter.get('/health', async (c) => {
  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const pm = new ProxyManager();
  const startTime = Date.now();

  const [cncHealth, pxHealth, uhdHealth, proxies] = await Promise.allSettled([
    // 1. CNCVerse Render backend
    (async () => {
      const t0 = Date.now();
      const res = await fetch('https://hrsl1.onrender.com/api/cookie', { signal: AbortSignal.timeout(6000) });
      const json = (await res.json()) as { success?: boolean; cookie_present?: boolean; cookie_timestamp?: number };
      return {
        status: res.ok && json.success ? 'healthy' : 'degraded',
        httpCode: res.status,
        latencyMs: Date.now() - t0,
        cookiePresent: json.cookie_present,
        cookieAgeSec: json.cookie_timestamp ? Math.floor(Date.now() / 1000 - json.cookie_timestamp) : null
      };
    })(),

    // 2. Piratexplay
    (async () => {
      const t0 = Date.now();
      const res = await fetch('https://piratexplay.cc', {
        headers: { 'User-Agent': 'Mozilla/5.0' },
        signal: AbortSignal.timeout(6000)
      });
      return {
        status: res.ok ? 'healthy' : 'degraded',
        httpCode: res.status,
        latencyMs: Date.now() - t0
      };
    })(),

    // 3. 4KHDHub
    (async () => {
      const t0 = Date.now();
      const res = await fetch('https://new6.hdhub4u.cl', {
        headers: { 'User-Agent': 'Mozilla/5.0' },
        signal: AbortSignal.timeout(6000)
      });
      return {
        status: res.ok ? 'healthy' : 'degraded',
        httpCode: res.status,
        latencyMs: Date.now() - t0
      };
    })(),

    // 4. Webshare Proxy Pool
    (async () => {
      const p = await pm.getProxies(d1kv, c.env.STREAM_CACHE);
      return {
        poolSize: p.length,
        status: p.length > 0 ? 'healthy' : 'empty'
      };
    })()
  ]);

  return c.json({
    status: 'ok',
    totalProbeTimeMs: Date.now() - startTime,
    providers: {
      cncverse: cncHealth.status === 'fulfilled' ? cncHealth.value : { status: 'error', reason: String(cncHealth.reason) },
      piratexplay: pxHealth.status === 'fulfilled' ? pxHealth.value : { status: 'error', reason: String(pxHealth.reason) },
      fourkhdhub: uhdHealth.status === 'fulfilled' ? uhdHealth.value : { status: 'error', reason: String(uhdHealth.reason) },
      proxyPool: proxies.status === 'fulfilled' ? proxies.value : { status: 'error', reason: String(proxies.reason) }
    }
  });
});