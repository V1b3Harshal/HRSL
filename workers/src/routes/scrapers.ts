import { Hono } from 'hono';
import { Bindings, ProviderId, normalizeProviderId } from '../types';

export const scraperRouter = new Hono<{ Bindings: Bindings }>();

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
  timestampHeader: string | undefined,
  signatureHeader: string | undefined
): Promise<boolean> {
  if (!timestampHeader || !signatureHeader) return false;
  const ts = parseInt(timestampHeader, 10);
  if (isNaN(ts) || Math.abs(Date.now() - ts) > 300000) return false;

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

  return timingSafeEqual(expectedHex.toLowerCase(), signatureHeader.trim().toLowerCase());
}

async function encryptPayload(data: unknown): Promise<{ iv: string; payload: string }> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(WORKER_AUTH_SECRET),
    { name: 'AES-GCM' },
    false,
    ['encrypt']
  );
  const encoded = new TextEncoder().encode(JSON.stringify(data));
  const cipherBuffer = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, encoded);

  const ivB64 = btoa(String.fromCharCode(...iv));
  const payloadB64 = btoa(String.fromCharCode(...new Uint8Array(cipherBuffer)));
  return { iv: ivB64, payload: payloadB64 };
}

export interface DynamicScraperConfig {
  id: string;
  version: number;
  name: string;
  domains: string[];
  requiresTurnstile: boolean;
  turnstileUrl?: string;
  cookieKeys?: string[];
  engineScript: string;
}

/**
 * Built-in dynamic JS scraper bundle.
 * Executed on client device inside sandboxed JS engine.
 */
const SCRAPER_CATALOG: Record<string, DynamicScraperConfig> = {
  netmirror: {
    id: 'netmirror',
    version: 1,
    name: 'NetMirror Fast Engine',
    domains: ['netmirror.gg', 'net52.cc', 'net22.cc'],
    requiresTurnstile: true,
    turnstileUrl: 'https://netmirror.gg/tv',
    cookieKeys: ['cf_clearance', 'user_token'],
    engineScript: `
      async function resolveStream(mediaId, season, episode) {
        const isTv = season > 0 || episode > 0;
        const playerUrl = isTv 
          ? "https://netmirror.gg/newtv/player.php?id=" + encodeURIComponent(mediaId) + "&se=" + season + "&ep=" + episode
          : "https://netmirror.gg/newtv/player.php?id=" + encodeURIComponent(mediaId);
        
        const resp = await http.get(playerUrl, {
          "User-Agent": "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/128.0.0.0 Mobile Safari/537.36",
          "Referer": "https://netmirror.gg/"
        });
        
        const m = resp.body.match(/source:\\s*['"](https?:\\\\/\\\\/[^'"]+)['"]/);
        if (m) {
          const streamUrl = m[1].replace(/\\\\/g, '');
          return {
            url: streamUrl,
            quality: 1080,
            isM3u8: streamUrl.includes('.m3u8'),
            headers: {
              "Referer": "https://netmirror.gg/",
              "User-Agent": "Mozilla/5.0 (Linux; Android 14; Mobile)"
            }
          };
        }
        return null;
      }
    `
  },
  auracinema: {
    id: 'auracinema',
    version: 1,
    name: 'Aura Cinema Engine',
    domains: ['api6.aoneroom.com', 'api5.aoneroom.com', 'api4.aoneroom.com', 'api3.aoneroom.com', 'apig.inmoviebox.com', 'macdn.aoneroom.com', 'bcdn.hakunaymatata.com'],
    requiresTurnstile: false,
    engineScript: `
      async function resolveStream(subjectId, season, episode) {
        const isTv = season > 0 || episode > 0;
        const url = isTv
          ? "https://api3.aoneroom.com/wefeed-mobile-bff/subject-api/play-info?subjectId=" + encodeURIComponent(subjectId) + "&se=" + season + "&ep=" + episode
          : "https://api3.aoneroom.com/wefeed-mobile-bff/subject-api/play-info?subjectId=" + encodeURIComponent(subjectId);
        
        const resp = await http.get(url, {
          "user-agent": "com.community.mbox.in/50020042 (Linux; U; Android 16)",
          "accept": "application/json"
        });
        
        const data = JSON.parse(resp.body);
        const streams = data?.data?.streams || [];
        if (streams.length > 0 && streams[0].url) {
          return {
            url: streams[0].url,
            quality: 1080,
            isM3u8: streams[0].url.includes('.m3u8')
          };
        }
        return null;
      }
    `
  }
};

/**
 * GET /api/v1/scrapers/sync
 * Returns encrypted dynamic scraper configs.
 */
scraperRouter.post('/sync', async (c) => {
  const rawBody = await c.req.text();
  const timestamp = c.req.header('x-app-timestamp');
  const signature = c.req.header('x-app-signature');

  const isAuthorized = await verifyAppSignature(rawBody, timestamp, signature);
  if (!isAuthorized) {
    return c.json({ error: 'Unauthorized: Invalid app signature' }, 401);
  }

  const encrypted = await encryptPayload({
    scrapers: Object.values(SCRAPER_CATALOG),
    timestamp: Date.now()
  });

  return c.json(encrypted);
});
