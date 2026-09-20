import { Hono } from 'hono';
import { Bindings, PipelineRecipe, ProviderId } from '../types';

export const pipelineRouter = new Hono<{ Bindings: Bindings }>();

// MovieBox signing primitives
const DEFAULT_SECRET_B64 = '76iRl07s0xSN9jqmEWAt79EBJZulIQIsV64FZr2O';
const MB_USER_AGENT =
  'com.community.mbox.in/50020042 (Linux; U; Android 16; en_IN; sdk_gphone64_x86_64; Build/BP22.250325.006; Cronet/133.0.6876.3)';

function base64ToBytes(b64: string): Uint8Array {
  const binaryString = atob(b64);
  const bytes = new Uint8Array(binaryString.length);
  for (let i = 0; i < binaryString.length; i++) {
    bytes[i] = binaryString.charCodeAt(i);
  }
  return bytes;
}

async function md5Hex(data: string | Uint8Array): Promise<string> {
  const bytes = typeof data === 'string' ? new TextEncoder().encode(data) : data;
  const hashBuffer = await crypto.subtle.digest('MD5', bytes);
  return Array.from(new Uint8Array(hashBuffer))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

async function hmacMd5Base64(keyBytes: Uint8Array, message: string): Promise<string> {
  const cryptoKey = await crypto.subtle.importKey(
    'raw',
    keyBytes,
    { name: 'HMAC', hash: 'MD5' },
    false,
    ['sign']
  );
  const msgBytes = new TextEncoder().encode(message);
  const sigBuffer = await crypto.subtle.sign('HMAC', cryptoKey, msgBytes);
  const bytes = new Uint8Array(sigBuffer);
  let binary = '';
  for (let i = 0; i < bytes.byteLength; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

async function generateClientToken(timestamp: number): Promise<string> {
  const tsStr = timestamp.toString();
  const reversed = tsStr.split('').reverse().join('');
  const hash = await md5Hex(reversed);
  return `${tsStr},${hash}`;
}

async function generateTrSignature(
  secretBytes: Uint8Array,
  method: string,
  accept: string,
  contentType: string,
  url: string,
  body: string | null,
  timestamp: number
): Promise<string> {
  const parsed = new URL(url);
  const path = parsed.pathname;

  const params: [string, string][] = [];
  parsed.searchParams.forEach((v, k) => params.push([k, v]));
  params.sort((a, b) => a[0].localeCompare(b[0]));

  const queryString = params.map(([k, v]) => `${k}=${v}`).join('&');
  const canonicalUrl = queryString ? `${path}?${queryString}` : path;

  let bodyLen = '';
  let bodyHash = '';
  if (body !== null) {
    const bBytes = new TextEncoder().encode(body);
    bodyLen = bBytes.length.toString();
    const trimmed = bBytes.slice(0, 102400);
    bodyHash = await md5Hex(trimmed);
  }

  const canonical = [
    method.toUpperCase(),
    accept || '',
    contentType || '',
    bodyLen,
    timestamp.toString(),
    bodyHash,
    canonicalUrl,
  ].join('\n');

  const sigB64 = await hmacMd5Base64(secretBytes, canonical);
  return `${timestamp}|2|${sigB64}`;
}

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

async function encryptRecipePayload(data: unknown): Promise<{ iv: string; payload: string }> {
  const iv = crypto.getRandomValues(new Uint8Array(12));

  // Use WORKER_AUTH_SECRET directly as the 256-bit AES-GCM key to match native Rust HrslNative.decryptRecipePayload
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(WORKER_AUTH_SECRET),
    { name: 'AES-GCM' },
    false,
    ['encrypt']
  );
  const encoded = new TextEncoder().encode(JSON.stringify(data));
  const cipherBuffer = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv },
    key,
    encoded
  );
  const ivB64 = btoa(String.fromCharCode(...iv));
  const payloadB64 = btoa(String.fromCharCode(...new Uint8Array(cipherBuffer)));
  return { iv: ivB64, payload: payloadB64 };
}

pipelineRouter.post('/recipe', async (c) => {
  const rawBody = await c.req.text();
  const timestamp = c.req.header('x-app-timestamp');
  const signature = c.req.header('x-app-signature');

  // Verify HMAC-SHA256 signature from native Rust core / client
  const isAuthorized = await verifyAppSignature(rawBody, timestamp, signature);
  if (!isAuthorized) {
    return c.json({ error: 'Unauthorized: Invalid app signature' }, 401);
  }

  let body: {
    provider: ProviderId;
    id: string;
    season?: number;
    episode?: number;
  };

  try {
    body = JSON.parse(rawBody);
  } catch {
    return c.json({ error: 'Malformed JSON payload' }, 400);
  }

  if (!body || !body.id) {
    return c.json({ error: 'Missing required field: id' }, 400);
  }

  const provider = body.provider || 'moviebox';
  const secretBytes = base64ToBytes(DEFAULT_SECRET_B64);
  const now = Date.now();

  if (provider === 'moviebox' || provider === 'moviebox_in' || provider === 'atlasglobal' || provider === 'tarangregional') {
    const isRegional = provider === 'moviebox_in' || provider === 'tarangregional';
    const apiBase = isRegional ? 'https://api3.aoneroom.com' : 'https://apig.inmoviebox.com';
    let cleanSubjectId = body.id.trim();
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
    const seNum = body.season || 1;
    const epNum = body.episode || 1;
    const isTv = (body.season !== undefined && body.season > 0) || (body.episode !== undefined && body.episode > 0);
    const rankUrl = `${apiBase}/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=4516404531735022304&page=1&perPage=1`;
    const playUrl = isTv
      ? `${apiBase}/wefeed-mobile-bff/subject-api/play-info?subjectId=${encodeURIComponent(cleanSubjectId)}&se=${seNum}&ep=${epNum}`
      : `${apiBase}/wefeed-mobile-bff/subject-api/play-info?subjectId=${encodeURIComponent(cleanSubjectId)}`;
    const rankToken = await generateClientToken(now);
    const rankSig = await generateTrSignature(secretBytes, 'GET', 'application/json', 'application/json', rankUrl, null, now);
    const playToken = await generateClientToken(now + 10);
    const playSig = await generateTrSignature(secretBytes, 'GET', 'application/json', 'application/json', playUrl, null, now + 10);

    const clientInfo = JSON.stringify({
      package_name: 'com.community.mbox.in',
      version_name: '3.0.03.0529.03',
      version_code: 50020042,
      os: 'android',
      os_version: '16',
      device_id: '8a9f5d6c2e1b4a30',
      install_store: 'ps',
      gaid: 'd7578036d13336cc',
      brand: 'google',
      model: 'SM-S918B',
      system_language: 'en',
      net: 'NETWORK_WIFI',
    });

    const recipe: PipelineRecipe = {
      provider,
      id: body.id,
      steps: [
        {
          id: 'step_auth',
          method: 'GET',
          url: rankUrl,
          headers: {
            'user-agent': MB_USER_AGENT,
            accept: 'application/json',
            'content-type': 'application/json',
            connection: 'keep-alive',
            'x-client-token': rankToken,
            'x-tr-signature': rankSig,
            'x-client-info': clientInfo,
          },
        },
        {
          id: 'step_play',
          method: 'GET',
          url: playUrl,
          headers: {
            'user-agent': MB_USER_AGENT,
            accept: 'application/json',
            'content-type': 'application/json',
            connection: 'keep-alive',
            'x-client-token': playToken,
            'x-tr-signature': playSig,
            'x-client-info': clientInfo,
          },
        },
      ],
      extractions: [
        {
          stepId: 'step_auth',
          type: 'JSON_PATH',
          target: 'headers.x-user.token',
          outputType: 'AUTH_HEADER',
          headerKey: 'Authorization',
        },
        {
          stepId: 'step_play',
          type: 'JSON_PATH',
          target: 'data.streams[0].url',
          outputType: 'STREAM_URL',
        },
      ],
      playbackHeaders: {
        Referer: apiBase,
        'User-Agent': MB_USER_AGENT,
      },
    };

    const encrypted = await encryptRecipePayload(recipe);
    return c.json({
      encrypted: true,
      iv: encrypted.iv,
      payload: encrypted.payload,
    });
  }

  if (provider === 'cncverse' || provider === 'cncverse_mobile') {
    const isMobile = provider === 'cncverse_mobile';
    const netmirrorUrl = `https://netmirror.gg/newtv/player.php?id=${encodeURIComponent(body.id)}`;
    const recipe: PipelineRecipe = {
      provider: provider,
      id: body.id,
      steps: [
        {
          id: 'step_netmirror_player',
          method: 'GET',
          url: netmirrorUrl,
          isCaptchaCandidate: true,
          headers: {
            Referer: isMobile ? 'https://net52.cc/mobile/home?app=1' : 'https://netmirror.gg/home',
            'User-Agent':
              'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36',
          },
        },
      ],
      extractions: [
        {
          stepId: 'step_netmirror_player',
          type: 'JSON_PATH',
          target: 'video_link',
          outputType: 'STREAM_URL',
        },
      ],
      playbackHeaders: {
        Referer: 'https://net52.cc',
        'User-Agent':
          'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36',
      },
    };

    const encrypted = await encryptRecipePayload(recipe);
    return c.json({
      encrypted: true,
      iv: encrypted.iv,
      payload: encrypted.payload,
    });
  }
  if (provider === 'piratexplay' || provider === '4khdhub') {
    return c.json({
      status: 'client_plugin',
      provider,
      message: `Provider '${provider}' uses secure in-memory DEX plugin architecture. Dynamic edge recipe bypassed to allow full multi-audio in-memory extractor engine.`,
    }, 200);
  }
  return c.json({ error: `Unknown provider: ${provider}` }, 400);
});
