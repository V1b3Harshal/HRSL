import { Hono } from 'hono';
import { Bindings } from '../types';
import { REMOTE_PLUGINS } from '../plugins/bundle';

export const pluginRouter = new Hono<{ Bindings: Bindings }>();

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

/**
 * POST /api/v1/plugins/sync
 * Returns all encrypted provider plugin bytecode bundles directly into RAM.
 * Zero files/DEX required in the APK bundle.
 */
pluginRouter.post('/sync', async (c) => {
  const rawBody = await c.req.text();
  const timestamp = c.req.header('x-app-timestamp');
  const signature = c.req.header('x-app-signature');

  const isAuthorized = await verifyAppSignature(rawBody, timestamp, signature);
  if (!isAuthorized) {
    return c.json({ error: 'Unauthorized: Invalid app signature' }, 401);
  }

  return c.json({
    success: true,
    version: 1,
    plugins: REMOTE_PLUGINS,
  });
});
