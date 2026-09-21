import { Hono } from 'hono';
import { Bindings } from '../types';
import { D1KVAdapter } from '../db/d1kv';

const imdbRouter = new Hono<{ Bindings: Bindings }>();

const IMDB_SUGGESTION_URL = 'https://v3.sg.media-imdb.com/suggestion/x';

const DEFAULT_HEADERS: Record<string, string> = {
  'User-Agent':
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
  'Accept': 'application/json',
};

const ADULT_REGEX =
  /\b(18\s*\+|18\s*plus|xxx|porn\w*|erotic\w*|erotica|jav|hentai|nsfw|ullu|kooku|primeplay|rabbit\s*movies|fliz|hot\s*shots|hot\s*web\s*series|hot\s*web|hot\s*romance|erotic\s*romance|adult\s*romance|chikooflix|desipapa|boon|neonx|uncensored\s*(?:adult|video|episodes?|clip|movie|scenes?)|uncensored|desi\s*bhabhi|bhabhi|aunty|savita\s*bhabhi|mia\s*khalifa|sunny\s*leone|dani\s*daniels|eva\s*elfie|kendra\s*lust|riley\s*reid|angela\s*white|lana\s*rhoades|brandi\s*love|bangbros|brazzers|sexy?\s*(?:video|clip|scene|movie)?|hot\s*scenes?|bold\s*scenes?|unrated\s*(?:version|edition|scenes?)|mms|webcam|nude|naked|strip\s*(?:club|show|tease)?|escort|call\s*girl|gupchup|hunters|cinemadaddi|mangoflix|besharams|redprime|moodfresh|hitprime)\b/i;

/**
 * Query IMDb Title Suggestion API (highly reliable, no GraphQL 403 blocks)
 */
async function queryImdb(title: string): Promise<{ legit: boolean; imdbId?: string; title?: string; year?: number }> {
  try {
    const sanitized = title.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '');
    if (!sanitized || sanitized.length < 2) {
      return { legit: false };
    }

    const url = `${IMDB_SUGGESTION_URL}/${encodeURIComponent(sanitized)}.json`;
    const resp = await fetch(url, {
      method: 'GET',
      headers: DEFAULT_HEADERS,
    });

    if (!resp.ok) {
      return { legit: false };
    }

    interface SuggestionItem {
      id?: string;
      l?: string;
      y?: number;
      q?: string;
      rank?: number;
    }
    const json = (await resp.json()) as { d?: SuggestionItem[] };
    const items = json?.d || [];

    for (const item of items) {
      const id: string = item.id || '';
      if (!id.startsWith('tt')) continue;

      const qType: string = (item.q || '').toLowerCase();
      // Only match genuine movie or TV series entities
      if (
        qType === 'feature' ||
        qType.includes('series') ||
        qType.includes('tv') ||
        qType === 'video' ||
        qType === 'short'
      ) {
        const year: number | undefined = item.y;
        const rank: number | undefined = item.rank;
        // Legit check: 21st century (year >= 1990) or notable classic (rank < 60000)
        if ((year && year >= 1990) || (rank && rank < 60000)) {
          return {
            legit: true,
            imdbId: id,
            title: item.l,
            year,
          };
        }
      }
    }

    return { legit: false };
  } catch {
    return { legit: false };
  }
}

/**
 * Intelligent verification with server-side regex, D1/KV learning blocklist, and IMDb GraphQL
 */
async function verifyTitleHelper(
  title: string,
  d1kv?: D1KVAdapter,
  kv?: KVNamespace
): Promise<{ legit: boolean; imdbId?: string; title?: string; year?: number; blocked?: boolean; cached?: boolean }> {
  const clean = title.toLowerCase().replace(/[^a-z0-9 ]/g, ' ').trim();

  // 1. Immediate server-side regex filter
  if (ADULT_REGEX.test(title) || ADULT_REGEX.test(clean)) {
    return { legit: false, blocked: true, cached: false };
  }

  const cacheKey = `imdb:verify:${clean}`;
  const blockKey = `blocklist:${clean}`;

  // 2. Check D1 / KV for learned blocklist & cached status
  if (d1kv) {
    try {
      const blocked = await d1kv.get(blockKey, 'json');
      // Only enforce blocklist if title or clean string actually matches adult regex
      if (blocked && (ADULT_REGEX.test(clean) || ADULT_REGEX.test(title))) {
        return { legit: false, blocked: true, cached: true };
      }

      const cached: any = await d1kv.get(cacheKey, 'json');
      if (cached) {
        return { ...cached, cached: true };
      }
    } catch {}
  } else if (kv) {
    try {
      const blocked = await kv.get(blockKey, 'json');
      if (blocked && (ADULT_REGEX.test(clean) || ADULT_REGEX.test(title))) {
        return { legit: false, blocked: true, cached: true };
      }

      const cached: any = await kv.get(cacheKey, 'json');
      if (cached) {
        return { ...cached, cached: true };
      }
    } catch {}
  }

  // 3. Query IMDb GraphQL (includeAdult: false)
  const result = await queryImdb(clean);

  // 4. Cache positive verified titles to preserve daily write quota
  if (result.legit) {
    if (d1kv) {
      try {
        await d1kv.put(cacheKey, JSON.stringify(result), {
          expirationTtl: 60 * 60 * 24 * 30, // 30 days
        });
      } catch {}
    } else if (kv) {
      try {
        await kv.put(cacheKey, JSON.stringify(result), {
          expirationTtl: 60 * 60 * 24 * 30, // 30 days
        });
      } catch {}
    }
    return { ...result, cached: false };
  }

  // Strict sanitization: if IMDb suggestions do not find a genuine title entity,
  // reject it as scraper junk (legit: false, blocked: true)
  return { legit: false, blocked: true, cached: false };
}

/**
 * GET /verify?title=Deadpool
 */
imdbRouter.get('/verify', async (c) => {
  const title = c.req.query('title')?.trim();
  if (!title) {
    return c.json({ error: 'Missing title query parameter' }, 400);
  }

  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const result = await verifyTitleHelper(title, d1kv, c.env.STREAM_CACHE);
  return c.json(result);
});

/**
 * POST /batch-verify
 * Body: { "titles": ["Deadpool", "Some Scraper Adult Video", "Loki"] }
 */
imdbRouter.post('/batch-verify', async (c) => {
  const body = await c.req.json().catch(() => ({}));
  const titles: string[] = body.titles || [];

  if (!Array.isArray(titles) || titles.length === 0) {
    return c.json({ error: 'Expected non-empty titles array' }, 400);
  }

  const results: Record<string, { legit: boolean; imdbId?: string; year?: number; blocked?: boolean }> = {};
  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const kv = c.env.STREAM_CACHE;

  // Process all titles concurrently
  await Promise.all(
    titles.map(async (t) => {
      const res = await verifyTitleHelper(t, d1kv, kv);
      results[t] = res;
    })
  );

  return c.json({ verified: results });
});

/**
 * POST /report-blocked
 * Learns blocked titles dynamically from client details/reports.
 * Saves to D1/KV permanently so all clients block it immediately.
 */
imdbRouter.post('/report-blocked', async (c) => {
  const body = await c.req.json().catch(() => ({}));
  const title = body.title?.trim();
  if (!title) {
    return c.json({ error: 'Missing title' }, 400);
  }

  const clean = title.toLowerCase().replace(/[^a-z0-9 ]/g, ' ').trim();

  // Safety filter: Only block if the title actually matches the adult regex
  if (!ADULT_REGEX.test(title) && !ADULT_REGEX.test(clean)) {
    return c.json({ success: true, title: clean, learned: false, ignored: true });
  }

  const reason = body.reason || 'client_reported';
  if (reason === 'unverified_batch_drop') {
    return c.json({ success: true, title, learned: false, ignored: true });
  }

  const blockKey = `blocklist:${clean}`;

  const payload = JSON.stringify({
    legit: false,
    blocked: true,
    reason,
    timestamp: Date.now(),
  });

  if (c.env.DB) {
    try {
      const d1kv = new D1KVAdapter(c.env.DB);
      await d1kv.put(blockKey, payload, { expirationTtl: 60 * 60 * 24 * 30 });
    } catch {}
  } else if (c.env.STREAM_CACHE) {
    try {
      await c.env.STREAM_CACHE.put(blockKey, payload, { expirationTtl: 60 * 60 * 24 * 30 });
    } catch {}
  }

  return c.json({ success: true, title: clean, learned: true });
});

export { imdbRouter };
