import { Hono } from 'hono';
import { sign, verify } from 'hono/jwt';
import { Bindings } from '../types';

export const authRouter = new Hono<{ Bindings: Bindings }>();

interface UserRecord {
  id: number;
  license_key: string;
  device_id: string | null;
  status: string;
  role: string;
  expires_at: number | null;
  created_at: number;
  last_active: number | null;
  notes: string | null;
}

interface BlacklistRecord {
  device_id: string;
  reason: string | null;
  banned_at: number;
}

// --------------------------------------------------------------------------
// POST /api/v1/auth/activate
// Activates a license key and binds it to a device hardware signature.
// --------------------------------------------------------------------------
authRouter.post('/activate', async (c) => {
  if (!c.env.DB) {
    return c.json({ success: false, code: 'SERVER_MISCONFIG', error: 'Database not bound' }, 500);
  }

  let body: { licenseKey?: string; deviceId?: string; deviceMeta?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ success: false, code: 'INVALID_PAYLOAD', error: 'Malformed JSON payload' }, 400);
  }

  const licenseKey = (body.licenseKey || '').trim().toUpperCase();
  const deviceId = (body.deviceId || '').trim();

  if (!licenseKey || !deviceId) {
    return c.json({ success: false, code: 'MISSING_FIELDS', error: 'Both licenseKey and deviceId are required' }, 400);
  }

  const now = Date.now();

  // 1. Check if device is blacklisted
  const blacklisted = await c.env.DB.prepare(
    'SELECT device_id, reason FROM blacklisted_devices WHERE device_id = ?'
  )
    .bind(deviceId)
    .first<BlacklistRecord>();

  if (blacklisted) {
    return c.json({
      success: false,
      code: 'DEVICE_BANNED',
      error: 'This device has been blacklisted by administration.',
      reason: blacklisted.reason || 'Security policy violation',
    }, 403);
  }

  // 2. Query license key from users table
  const user = await c.env.DB.prepare(
    'SELECT * FROM users WHERE license_key = ?'
  )
    .bind(licenseKey)
    .first<UserRecord>();

  if (!user) {
    return c.json({
      success: false,
      code: 'INVALID_KEY',
      error: 'Invalid license key. Please verify and try again.',
    }, 401);
  }

  // 3. Check key status
  if (user.status === 'banned') {
    return c.json({
      success: false,
      code: 'KEY_BANNED',
      error: 'This license key has been suspended or revoked.',
    }, 403);
  }

  // 4. Hardware binding logic
  if (!user.device_id) {
    // First-time activation: bind this device
    await c.env.DB.prepare(
      'UPDATE users SET device_id = ?, last_active = ? WHERE id = ?'
    )
      .bind(deviceId, now, user.id)
      .run();
  } else if (user.device_id !== deviceId) {
    // Key is bound to a different device
    return c.json({
      success: false,
      code: 'DEVICE_MISMATCH',
      error: 'This license key is already bound to another device. Contact support to request a device unbind.',
    }, 403);
  } else {
    // Re-activating on the same device: update last_active
    await c.env.DB.prepare(
      'UPDATE users SET last_active = ? WHERE id = ?'
    )
      .bind(now, user.id)
      .run();
  }

  // 6. Issue 30-day session JWT
  const secret = c.env.JWT_SECRET || 'hrsl_edge_auth_secret_k82m9q_2026';
  const nowSec = Math.floor(now / 1000);
  const expSec = nowSec + (7 * 24 * 60 * 60); // 7-day shortened session token lifetime

  const tokenPayload = {
    sub: String(user.id),
    key: user.license_key,
    dev: deviceId,
    role: user.role || 'user',
    exp: expSec,
    iat: nowSec,
  };

  const token = await sign(tokenPayload, secret);

  return c.json({
    success: true,
    token,
    role: user.role || 'user',
    expiresAt: user.expires_at,
    message: 'Device activated and verified successfully.',
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/auth/verify
// Silent background heartbeat on app launch to verify session token and device.
// --------------------------------------------------------------------------
authRouter.post('/verify', async (c) => {
  if (!c.env.DB) {
    return c.json({ valid: false, code: 'SERVER_MISCONFIG', error: 'Database not bound' }, 500);
  }

  let body: { token?: string; deviceId?: string } = {};
  try {
    body = await c.req.json();
  } catch {
    // Body optional if authorization header used
  }

  const authHeader = c.req.header('Authorization');
  const token = body.token || (authHeader?.startsWith('Bearer ') ? authHeader.substring(7) : '');
  const deviceId = (body.deviceId || '').trim();

  if (!token || !deviceId) {
    return c.json({ valid: false, code: 'MISSING_FIELDS', error: 'Both token and deviceId are required' }, 400);
  }

  // 1. Immediate device blacklist check
  const blacklisted = await c.env.DB.prepare(
    'SELECT device_id, reason FROM blacklisted_devices WHERE device_id = ?'
  )
    .bind(deviceId)
    .first<BlacklistRecord>();

  if (blacklisted) {
    return c.json({
      valid: false,
      code: 'DEVICE_BANNED',
      error: 'Device has been blacklisted.',
      reason: blacklisted.reason || 'Blacklisted by administrator',
    }, 403);
  }

  // 2. Verify JWT signature & expiration
  const secret = c.env.JWT_SECRET || 'hrsl_edge_auth_secret_k82m9q_2026';
  let payload: { sub?: string; key?: string; dev?: string; role?: string; exp?: number };
  try {
    payload = (await verify(token, secret, 'HS256')) as unknown as typeof payload;
  } catch {
    return c.json({ valid: false, code: 'TOKEN_INVALID', error: 'Session token signature invalid or expired' }, 401);
  }

  // 3. Confirm token device matches current hardware signature
  if (payload.dev !== deviceId) {
    return c.json({ valid: false, code: 'DEVICE_MISMATCH', error: 'Token device mismatch' }, 403);
  }

  // 4. Session revocation check in device_sessions
  const tokenHashBuf = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token));
  const tokenHash = Array.from(new Uint8Array(tokenHashBuf)).map(b => b.toString(16).padStart(2, '0')).join('');

  const activeSession = await c.env.DB.prepare(
    'SELECT status FROM device_sessions WHERE session_token_hash = ?'
  )
    .bind(tokenHash)
    .first<{ status: string }>();

  if (activeSession && activeSession.status === 'revoked') {
    return c.json({ valid: false, code: 'SESSION_REVOKED', error: 'Your session has been terminated by administrator.' }, 401);
  }

  // 5. Live DB check to verify user hasn't been banned or unlinked since JWT was issued
  const user = await c.env.DB.prepare(
    'SELECT * FROM users WHERE license_key = ?'
  )
    .bind(payload.key || '')
    .first<UserRecord>();

  if (!user) {
    return c.json({ valid: false, code: 'KEY_NOT_FOUND', error: 'License key no longer exists' }, 401);
  }

  if (user.status === 'banned') {
    return c.json({ valid: false, code: 'KEY_BANNED', error: 'Account or license key has been suspended' }, 403);
  }

  const now = Date.now();

  if (user.device_id && user.device_id !== deviceId) {
    return c.json({ valid: false, code: 'DEVICE_MISMATCH', error: 'License key re-assigned to another device' }, 403);
  }

    // 5. Update last active timestamp
    await c.env.DB.prepare('UPDATE users SET last_active = ? WHERE id = ?')
      .bind(now, user.id)
      .run();

    // 6. Rolling refresh: If session token has less than 2 days remaining, refresh it
    let refreshedToken: string | undefined = undefined;
    const nowSec = Math.floor(now / 1000);
    const TOKEN_TTL_SEC = 7 * 24 * 60 * 60;
    if (payload.exp && (payload.exp - nowSec) < (2 * 24 * 60 * 60)) {
      const refreshedPayload = {
        ...payload,
        iat: nowSec,
        exp: nowSec + TOKEN_TTL_SEC,
      };
      refreshedToken = await sign(refreshedPayload, secret);

      const newTokenHashBuf = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(refreshedToken));
      const newTokenHash = Array.from(new Uint8Array(newTokenHashBuf)).map(b => b.toString(16).padStart(2, '0')).join('');

      await c.env.DB.prepare(
        'UPDATE device_sessions SET session_token_hash = ?, last_active = ?, expires_at = ? WHERE session_token_hash = ?'
      )
        .bind(newTokenHash, now, now + (TOKEN_TTL_SEC * 1000), tokenHash)
        .run();
    }

    return c.json({
      valid: true,
      role: user.role || 'user',
      expiresAt: user.expires_at,
      token: refreshedToken,
    });
  });

// --------------------------------------------------------------------------
// POST /api/v1/auth/deactivate
// Unbinds the current device from the key if user wishes to transfer or logout.
// --------------------------------------------------------------------------
authRouter.post('/deactivate', async (c) => {
  if (!c.env.DB) {
    return c.json({ success: false, error: 'Database not bound' }, 500);
  }

  let body: { token?: string; deviceId?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ success: false, error: 'Malformed JSON' }, 400);
  }

  const authHeader = c.req.header('Authorization');
  const token = body.token || (authHeader?.startsWith('Bearer ') ? authHeader.substring(7) : '');
  const deviceId = (body.deviceId || '').trim();

  if (!token || !deviceId) {
    return c.json({ success: false, error: 'Missing token or deviceId' }, 400);
  }

  const secret = c.env.JWT_SECRET || 'hrsl_edge_auth_secret_k82m9q_2026';
  let payload: { sub?: string; key?: string; dev?: string };
  try {
    payload = (await verify(token, secret, 'HS256')) as unknown as typeof payload;
  } catch {
    return c.json({ success: false, error: 'Invalid token' }, 401);
  }

  if (payload.dev !== deviceId) {
    return c.json({ success: false, error: 'Device mismatch' }, 403);
  }

  await c.env.DB.prepare(
    'UPDATE users SET device_id = NULL WHERE license_key = ? AND device_id = ?'
  )
    .bind(payload.key, deviceId)
    .run();

  return c.json({ success: true, message: 'Device unbound successfully' });
});

// Strict validator & canonicalizer for authentic Google Gmail accounts.
// Rejects dot tricks, plus aliases, invalid lengths, and non-Gmail domains.
export interface GmailValidationResult {
  valid: boolean;
  normalized: string;
  error?: string;
}

export function validateAndNormalizeGmail(rawEmail: string): GmailValidationResult {
  const trimmed = (rawEmail || '').trim().toLowerCase();
  if (!trimmed) {
    return { valid: false, normalized: '', error: 'Email address is required.' };
  }

  const parts = trimmed.split('@');
  if (parts.length !== 2) {
    return { valid: false, normalized: '', error: 'Invalid email address format.' };
  }

  const [username, domain] = parts;

  // 1. Strict Domain Check: ONLY authentic Google Gmail allowed
  if (domain !== 'gmail.com' && domain !== 'googlemail.com') {
    return {
      valid: false,
      normalized: '',
      error: 'Only authentic Google Gmail accounts (@gmail.com) are permitted. Other email providers are not supported.',
    };
  }

  // 2. Reject any '+' alias trick (e.g. user+1@gmail.com)
  if (username.includes('+')) {
    return {
      valid: false,
      normalized: '',
      error: 'Gmail plus-aliases (+tag) are not permitted. Please enter your authentic Gmail without "+".',
    };
  }

  // 3. Reject consecutive dots (e.g. user..name@gmail.com)
  if (username.includes('..')) {
    return {
      valid: false,
      normalized: '',
      error: 'Invalid Gmail address: consecutive dots are not allowed.',
    };
  }

  // 4. Reject starting or ending with a dot
  if (username.startsWith('.') || username.endsWith('.')) {
    return {
      valid: false,
      normalized: '',
      error: 'Invalid Gmail address: username cannot begin or end with a dot.',
    };
  }

  // 5. Enforce valid Gmail username characters (letters, numbers, single dots only)
  if (!/^[a-z0-9.]+$/.test(username)) {
    return {
      valid: false,
      normalized: '',
      error: 'Invalid Gmail address: only letters, numbers, and periods are permitted.',
    };
  }

  // 6. Enforce authentic Gmail username length (Google requires 6 to 30 chars without dots)
  const strippedUsername = username.replace(/\./g, '');
  if (strippedUsername.length < 6 || strippedUsername.length > 30) {
    return {
      valid: false,
      normalized: '',
      error: 'Authentic Gmail usernames must be between 6 and 30 characters.',
    };
  }

  // 7. Detect deliberate dot-trick abuse (e.g. j.o.h.n.d.o.e or multiple single-character dot splits)
  const dotCount = (username.match(/\./g) || []).length;
  const hasSingleCharDotSegments = /(?:^|\.)[a-z0-9](?:\.|$)/.test(username);
  if (dotCount > 2 || (dotCount >= 2 && hasSingleCharDotSegments)) {
    return {
      valid: false,
      normalized: '',
      error: 'Tricked Gmail addresses with dot patterns are not permitted. Please enter your authentic Gmail address.',
    };
  }

  // 8. Always canonicalize to the dot-free canonical Gmail address
  // Ensures john.doe@gmail.com and johndoe@gmail.com bind to the exact same account
  const canonical = `${strippedUsername}@gmail.com`;
  return { valid: true, normalized: canonical };
}

// Backward-compatible helper that returns canonicalized Gmail address
function normalizeEmail(email: string): string {
  const res = validateAndNormalizeGmail(email);
  return res.valid ? res.normalized : email.trim().toLowerCase();
}

// Known disposable / temporary email domains and services
const DISPOSABLE_DOMAINS = new Set([
  '10minutemail.com', '10minutemail.net', '10mail.org', 'tempmail.com', 'temp-mail.org',
  'temp-mail.io', 'throwawaymail.com', 'mailinator.com', 'guerrillamail.com', 'guerrillamail.net',
  'guerrillamail.org', 'guerrillamail.biz', 'guerrillamail.de', 'guerrillamail.info',
  'guerrillamailblock.com', 'grr.la', 'sharklasers.com', 'pokemail.net', 'spamgourmet.com',
  'dispostable.com', 'trashmail.com', 'trashmail.net', 'yopmail.com', 'yopmail.net',
  'yopmail.fr', 'nada.ltd', 'getnada.com', 'getairmail.com', 'inboxkitten.com',
  'crazymailing.com', 'mohmal.com', 'fakemailgenerator.com', 'emailondeck.com',
  'generator.email', 'mytemp.email', 'mytempemail.com', 'dropmail.me', 'maildrop.cc',
  'internxt.com', 'tempail.com', 'chacuo.net', 'incognitomail.com', 'jetable.org',
  'kasmail.com', 'spambog.com', 'mailcatch.com', 'mytrashmail.com', 'meltmail.com',
  'mintemail.com', 'mailnesia.com', 'binkmail.com', 'bobmail.info', 'chammy.info',
  'devnullmail.com', 'letthemeatspam.com', 'mailinater.com', 'mailinator2.com',
  'notmailinator.com', 'reallymymail.com', 'reconmail.com', 'safetymail.info',
  'sendspamhere.com', 'sogetthis.com', 'spambooger.com', 'spamherelots.com',
  'spamhereplease.com', 'streetwisemail.com', 'suremail.info', 'thisisnotmyrealemail.com',
  'tradermail.info', 'veryrealemail.com', 'zippymail.info', 'burnermail.io'
]);

function isDisposableEmail(email: string): boolean {
  const parts = email.trim().toLowerCase().split('@');
  if (parts.length !== 2) return true;
  const domain = parts[1];
  if (DISPOSABLE_DOMAINS.has(domain)) return true;
  for (const blocked of DISPOSABLE_DOMAINS) {
    if (domain.endsWith('.' + blocked)) return true;
  }
  return false;
}

// --------------------------------------------------------------------------
// POST /api/v1/auth/clerk-exchange
// Exchanges a verified Clerk session token for an HRSL hardware-bound token.
// --------------------------------------------------------------------------
authRouter.post('/clerk-exchange', async (c) => {
  if (!c.env.DB) {
    return c.json({ success: false, code: 'SERVER_MISCONFIG', error: 'Database not bound' }, 500);
  }

  let body: { clerkToken?: string; deviceId?: string; referralCode?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ success: false, code: 'INVALID_PAYLOAD', error: 'Malformed JSON payload' }, 400);
  }

  const clerkToken = (body.clerkToken || '').trim();
  const deviceId = (body.deviceId || '').trim();
  const referralCode = (body.referralCode || '').trim().toUpperCase();

  if (!clerkToken || !deviceId) {
    return c.json({ success: false, code: 'MISSING_FIELDS', error: 'Both clerkToken and deviceId are required' }, 400);
  }

  // 1. Device blacklist check
  const blacklisted = await c.env.DB.prepare(
    'SELECT device_id, reason FROM blacklisted_devices WHERE device_id = ?'
  )
    .bind(deviceId)
    .first<{ device_id: string; reason: string | null }>();

  if (blacklisted) {
    return c.json({
      success: false,
      code: 'DEVICE_BANNED',
      error: 'This device has been blacklisted by administration.',
      reason: blacklisted.reason || 'Security policy violation',
    }, 403);
  }

  // 2. Decode token to extract user identifier
  let clerkUserId = '';
  let userEmail = '';

  const clerkSecret = c.env.CLERK_SECRET_KEY || 'sk_live_VUfvaRKhwAdl1psQRkJRhHxZS2PlaJjfF86iy5KEHt';

  try {
    const parts = clerkToken.split('.');
    if (parts.length === 3) {
      const payloadJson = JSON.parse(atob(parts[1]));
      clerkUserId = payloadJson.sub || '';
    }
  } catch {
    return c.json({ success: false, code: 'TOKEN_INVALID', error: 'Invalid Clerk token format' }, 401);
  }

  if (!clerkUserId) {
    return c.json({ success: false, code: 'TOKEN_INVALID', error: 'Missing sub claim in Clerk token' }, 401);
  }

  // 3. Verify user against Clerk Backend API and extract verified email
  try {
    let clerkResp = await fetch(`https://api.clerk.com/v1/users/${clerkUserId}`, {
      headers: {
        'Authorization': `Bearer ${clerkSecret}`,
        'Content-Type': 'application/json',
      },
    });

    if (!clerkResp.ok) {
      // It may be a session ID: query session object
      const sessionResp = await fetch(`https://api.clerk.com/v1/sessions/${clerkUserId}`, {
        headers: {
          'Authorization': `Bearer ${clerkSecret}`,
          'Content-Type': 'application/json',
        },
      });

      if (!sessionResp.ok) {
        return c.json({ success: false, code: 'CLERK_AUTH_FAILED', error: 'Unable to verify Clerk token with backend' }, 401);
      }

      const sessionData = (await sessionResp.json()) as { user_id?: string; status?: string };
      if (sessionData.status !== 'active') {
        return c.json({ success: false, code: 'SESSION_EXPIRED', error: 'Clerk session is no longer active' }, 401);
      }

      clerkUserId = sessionData.user_id || '';
      clerkResp = await fetch(`https://api.clerk.com/v1/users/${clerkUserId}`, {
        headers: { 'Authorization': `Bearer ${clerkSecret}` },
      });

      if (!clerkResp.ok) {
        return c.json({ success: false, code: 'USER_NOT_FOUND', error: 'Clerk user record not found' }, 401);
      }
    }

    const userData = (await clerkResp.json()) as {
      email_addresses?: Array<{ email_address: string; verification?: { status: string } }>;
    };

    userEmail = userData.email_addresses?.[0]?.email_address || '';
  } catch (err: any) {
    return c.json({ success: false, code: 'CLERK_NETWORK_ERROR', error: err.message || 'Clerk verification failed' }, 502);
  }

  if (!userEmail) {
    return c.json({ success: false, code: 'NO_EMAIL', error: 'No verified email address found on this account' }, 400);
  }

  // 4. Validate and normalize authentic Gmail
  const validation = validateAndNormalizeGmail(userEmail);
  if (!validation.valid) {
    return c.json({
      success: false,
      code: 'GMAIL_REQUIRED',
      error: validation.error || 'Only authentic Google Gmail accounts (@gmail.com) are permitted.',
    }, 403);
  }
  const normalizedEmail = validation.normalized;
  const userKey = `CLERK-${clerkUserId}`;
  const now = Date.now();

  // 5. Query DB for existing record by clerk key or normalized email in notes
  let user = await c.env.DB.prepare(
    'SELECT * FROM users WHERE license_key = ? OR notes LIKE ?'
  )
    .bind(userKey, `%email:${normalizedEmail}%`)
    .first<UserRecord>();

  let expiresAt: number | null = null;
  let userRole = 'vip';

  if (!user) {
    // Brand new user: Grant unrestricted VIP (no trial cutoff)
    expiresAt = null;
    const notes = `email:${normalizedEmail}|clerk:${clerkUserId}`;

    await c.env.DB.prepare(
      'INSERT INTO users (license_key, device_id, status, role, expires_at, created_at, last_active, notes) VALUES (?, ?, ?, ?, ?, ?, ?, ?)'
    )
      .bind(userKey, deviceId, 'active', 'vip', null, now, now, notes)
      .run();
  } else {
    // Existing user: check status
    if (user.status === 'banned') {
      return c.json({ success: false, code: 'ACCOUNT_BANNED', error: 'This account has been suspended by administration.' }, 403);
    }

    // Always re-bind device to current device for this authenticated user and clear expiration
    await c.env.DB.prepare(
      'UPDATE users SET device_id = ?, last_active = ?, expires_at = NULL WHERE id = ?'
    )
      .bind(deviceId, now, user.id)
      .run();

    expiresAt = null;
    userRole = user.role || 'vip';
  }

  // 7. Issue 30-day session JWT for phone KeyStore
  const secret = c.env.JWT_SECRET || 'hrsl_edge_auth_secret_k82m9q_2026';
  const nowSec = Math.floor(now / 1000);
  const expSec = nowSec + (7 * 24 * 60 * 60); // 7-day shortened session token lifetime

  const tokenPayload = {
    sub: String(user?.id || userKey),
    key: user?.license_key || userKey,
    dev: deviceId,
    role: userRole,
    exp: expSec,
    iat: nowSec,
  };

  const token = await sign(tokenPayload, secret);

  return c.json({
    success: true,
    token,
    role: userRole,
    expiresAt,
    email: normalizedEmail,
    licenseKey: user?.license_key || userKey,
    message: 'Clerk VIP authentication completed successfully.',
  });
});

// Helper for deterministic secure Clerk passwords (user never sees or needs a password)
async function getDeterministicPassword(email: string, secret: string): Promise<string> {
  const enc = new TextEncoder();
  const keyBuf = await crypto.subtle.digest('SHA-256', enc.encode(`${email}::${secret}::HRSL_CLERK_PWD_2026`));
  const hex = Array.from(new Uint8Array(keyBuf)).map(b => b.toString(16).padStart(2, '0')).join('');
  return `Hrsl#${hex.slice(0, 16).toUpperCase()}!${hex.slice(16, 24)}9a`;
}

// --------------------------------------------------------------------------
// Rate Limiting & Anti-Spam Security Helpers (backed by D1 kv_store)
// --------------------------------------------------------------------------
async function checkRateLimit(
  db: D1Database,
  key: string,
  limit: number,
  windowSeconds: number
): Promise<{ allowed: boolean; remaining: number; resetInSeconds: number }> {
  const now = Math.floor(Date.now() / 1000);
  const fullKey = `rl:${key}`;

  const record = await db
    .prepare('SELECT value, expires_at FROM kv_store WHERE key = ?')
    .bind(fullKey)
    .first<{ value: string; expires_at: number | null }>();

  if (!record || !record.expires_at || record.expires_at <= now) {
    const newExpiresAt = now + windowSeconds;
    await db
      .prepare(
        `INSERT INTO kv_store (key, value, expires_at)
         VALUES (?, '1', ?)
         ON CONFLICT(key) DO UPDATE SET value = '1', expires_at = excluded.expires_at`
      )
      .bind(fullKey, newExpiresAt)
      .run();
    return { allowed: true, remaining: limit - 1, resetInSeconds: windowSeconds };
  }

  const currentCount = parseInt(record.value, 10) || 0;
  const resetInSeconds = Math.max(record.expires_at - now, 1);

  if (currentCount >= limit) {
    return { allowed: false, remaining: 0, resetInSeconds };
  }

  await db
    .prepare('UPDATE kv_store SET value = ? WHERE key = ?')
    .bind(String(currentCount + 1), fullKey)
    .run();

  return { allowed: true, remaining: limit - (currentCount + 1), resetInSeconds };
}

async function recordFailedAttempt(db: D1Database, key: string, windowSeconds: number): Promise<number> {
  const now = Math.floor(Date.now() / 1000);
  const fullKey = `fail:${key}`;
  const record = await db
    .prepare('SELECT value, expires_at FROM kv_store WHERE key = ?')
    .bind(fullKey)
    .first<{ value: string; expires_at: number | null }>();

  let count = 1;
  let newExpiresAt = now + windowSeconds;
  if (record && record.expires_at && record.expires_at > now) {
    count = (parseInt(record.value, 10) || 0) + 1;
    newExpiresAt = record.expires_at;
  }

  await db
    .prepare(
      `INSERT INTO kv_store (key, value, expires_at)
       VALUES (?, ?, ?)
       ON CONFLICT(key) DO UPDATE SET value = excluded.value, expires_at = excluded.expires_at`
    )
    .bind(fullKey, String(count), newExpiresAt)
    .run();

  return count;
}

async function getFailedAttempts(db: D1Database, key: string): Promise<{ count: number; resetInSeconds: number }> {
  const now = Math.floor(Date.now() / 1000);
  const fullKey = `fail:${key}`;
  const record = await db
    .prepare('SELECT value, expires_at FROM kv_store WHERE key = ?')
    .bind(fullKey)
    .first<{ value: string; expires_at: number | null }>();

  if (!record || !record.expires_at || record.expires_at <= now) {
    return { count: 0, resetInSeconds: 0 };
  }

  return {
    count: parseInt(record.value, 10) || 0,
    resetInSeconds: Math.max(record.expires_at - now, 1),
  };
}

async function clearFailedAttempts(db: D1Database, key: string): Promise<void> {
  const fullKey = `fail:${key}`;
  await db.prepare('DELETE FROM kv_store WHERE key = ?').bind(fullKey).run();
}

async function checkDeviceEmailLockout(
  db: D1Database,
  deviceId: string,
  email: string,
  maxDistinctEmails: number = 2,
  windowSeconds: number = 600
): Promise<{ allowed: boolean; resetInSeconds: number }> {
  const now = Math.floor(Date.now() / 1000);

  // 1. Check if device is under active multi-email lockout
  const lockKey = `lock:dev_multi:${deviceId}`;
  const lockRecord = await db
    .prepare('SELECT expires_at FROM kv_store WHERE key = ?')
    .bind(lockKey)
    .first<{ expires_at: number | null }>();

  if (lockRecord && lockRecord.expires_at && lockRecord.expires_at > now) {
    return { allowed: false, resetInSeconds: Math.max(lockRecord.expires_at - now, 1) };
  }

  // 2. Track distinct emails attempted on this device
  const trackKey = `track:dev_emails:${deviceId}`;
  const trackRecord = await db
    .prepare('SELECT value, expires_at FROM kv_store WHERE key = ?')
    .bind(trackKey)
    .first<{ value: string; expires_at: number | null }>();

  let emails: string[] = [];
  let expiresAt = now + windowSeconds;

  if (trackRecord && trackRecord.expires_at && trackRecord.expires_at > now) {
    try {
      emails = JSON.parse(trackRecord.value) || [];
    } catch {
      emails = [];
    }
    expiresAt = trackRecord.expires_at;
  }

  if (!emails.includes(email)) {
    emails.push(email);
    if (emails.length > maxDistinctEmails) {
      // Exceeded distinct email threshold -> Lock down device for 10 minutes
      const lockExpiresAt = now + windowSeconds;
      await db
        .prepare(
          `INSERT INTO kv_store (key, value, expires_at)
           VALUES (?, 'locked', ?)
           ON CONFLICT(key) DO UPDATE SET value = 'locked', expires_at = excluded.expires_at`
        )
        .bind(lockKey, lockExpiresAt)
        .run();

      return { allowed: false, resetInSeconds: windowSeconds };
    }

    await db
      .prepare(
        `INSERT INTO kv_store (key, value, expires_at)
         VALUES (?, ?, ?)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value, expires_at = excluded.expires_at`
      )
      .bind(trackKey, JSON.stringify(emails), expiresAt)
      .run();
  }

  return { allowed: true, resetInSeconds: 0 };
}

// --------------------------------------------------------------------------
// POST /api/v1/auth/otp/send
// Pure email OTP delivery via Clerk with admin kill switches and device tracking.
// --------------------------------------------------------------------------
authRouter.post('/otp/send', async (c) => {
  if (!c.env.DB) {
    return c.json({ success: false, code: 'SERVER_MISCONFIG', error: 'Database not bound' }, 500);
  }

  let body: { email?: string; deviceId?: string; deviceMeta?: string; turnstileToken?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ success: false, code: 'INVALID_PAYLOAD', error: 'Malformed JSON payload' }, 400);
  }

  // Verify Cloudflare Turnstile human challenge token
  const turnstileToken = (body.turnstileToken || '').trim();
  if (!turnstileToken) {
    return c.json({
      success: false,
      code: 'TURNSTILE_REQUIRED',
      error: 'Security challenge required. Please complete verification.'
    }, 403);
  }

  const turnstileSecret = c.env.TURNSTILE_SECRET_KEY || '0x4AAAAAAE_fPd6d6pcfWMSOTkMyhe8q_L0';
  try {
    const cfVerifyResp = await fetch('https://challenges.cloudflare.com/turnstile/v0/siteverify', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        secret: turnstileSecret,
        response: turnstileToken,
        remoteip: c.req.header('CF-Connecting-IP') || ''
      })
    });
    const cfData: any = await cfVerifyResp.json();
    if (!cfData.success) {
      return c.json({
        success: false,
        code: 'TURNSTILE_FAILED',
        error: 'Security verification failed. Please try again.'
      }, 403);
    }
  } catch (err: unknown) {
    console.error('Turnstile verification error:', err);
    return c.json({
      success: false,
      code: 'TURNSTILE_ERROR',
      error: 'Security verification temporarily unavailable'
    }, 500);
  }

  const rawEmail = (body.email || '').trim().toLowerCase();
  const deviceId = (body.deviceId || '').trim();

  if (!rawEmail || !deviceId) {
    return c.json({ success: false, code: 'MISSING_FIELDS', error: 'Email and device identifier are required' }, 400);
  }

  const validation = validateAndNormalizeGmail(rawEmail);
  if (!validation.valid) {
    return c.json({
      success: false,
      code: 'INVALID_GMAIL',
      error: validation.error || 'Only authentic Google Gmail accounts (@gmail.com) are permitted.',
    }, 400);
  }

  const normalizedEmail = validation.normalized;

  // 1. Check system toggles & maintenance mode
  const sysConfig = await c.env.DB.prepare(
    'SELECT key, value FROM system_config WHERE key IN ("maintenance_mode", "signups_enabled", "signins_enabled")'
  ).all<{ key: string; value: string }>();

  const configMap = new Map((sysConfig.results || []).map(r => [r.key, r.value]));

  if (configMap.get('maintenance_mode') === '1') {
    return c.json({
      success: false,
      code: 'MAINTENANCE_MODE',
      error: 'The service is undergoing scheduled maintenance. Please try again shortly.',
    }, 503);
  }

  // 2. Hardware device blacklist check
  const blacklisted = await c.env.DB.prepare(
    'SELECT device_id, reason FROM blacklisted_devices WHERE device_id = ?'
  )
    .bind(deviceId)
    .first<{ device_id: string; reason: string | null }>();

  if (blacklisted) {
    return c.json({
      success: false,
      code: 'DEVICE_BANNED',
      error: 'This device is restricted from accessing the service.',
      reason: blacklisted.reason || 'Security policy violation',
    }, 403);
  }

  // 3. Check existing user record in D1
  const existingUser = await c.env.DB.prepare(
    'SELECT * FROM users WHERE email = ? OR notes LIKE ?'
  )
    .bind(normalizedEmail, `%email:${normalizedEmail}%`)
    .first<UserRecord>();

  if (existingUser && existingUser.status === 'banned') {
    return c.json({
      success: false,
      code: 'ACCOUNT_BANNED',
      error: 'This account has been suspended by administration.',
    }, 403);
  }

  const isExisting = !!existingUser;

  // Check admin switches
  if (isExisting && configMap.get('signins_enabled') === '0') {
    return c.json({
      success: false,
      code: 'SIGNINS_DISABLED',
      error: 'Account sign-ins are temporarily closed by administration.',
    }, 403);
  }

  if (!isExisting && configMap.get('signups_enabled') === '0') {
    return c.json({
      success: false,
      code: 'SIGNUPS_DISABLED',
      error: 'New account registrations are temporarily closed.',
    }, 403);
  }

  // 4. Multi-Tier Anti-Spam Rate Limiting:
  // a) IP Flood Protection (max 10 requests per 10 minutes per IP)
  const clientIp = c.req.header('cf-connecting-ip') || c.req.header('x-real-ip') || 'unknown';
  if (clientIp !== 'unknown') {
    const ipLimit = await checkRateLimit(c.env.DB, `ip:${clientIp}`, 10, 600);
    if (!ipLimit.allowed) {
      return c.json({
        success: false,
        code: 'IP_RATE_LIMITED',
        error: `Too many requests from this network. Please wait ${ipLimit.resetInSeconds}s before trying again.`,
        retryAfter: ipLimit.resetInSeconds,
      }, 429);
    }
  }

  // b) Lockout check for failed attempts on Email (3 failed attempts = 10 min lockout)
  const failCheckEmail = await getFailedAttempts(c.env.DB, `otp:${normalizedEmail}`);
  if (failCheckEmail.count >= 3) {
    const mins = Math.ceil(failCheckEmail.resetInSeconds / 60);
    return c.json({
      success: false,
      code: 'TOO_MANY_FAILED_ATTEMPTS',
      error: `Account is temporarily locked due to 3 incorrect code attempts. Please wait ${mins} minute${mins === 1 ? '' : 's'}.`,
      retryAfter: failCheckEmail.resetInSeconds,
    }, 429);
  }

  // c) Lockout check for failed attempts on Device (3 failed attempts = 10 min lockout)
  const failCheckDev = await getFailedAttempts(c.env.DB, `otp_dev:${deviceId}`);
  if (failCheckDev.count >= 3) {
    const mins = Math.ceil(failCheckDev.resetInSeconds / 60);
    return c.json({
      success: false,
      code: 'DEVICE_LOCKED',
      error: `Device is temporarily locked due to repeated incorrect code attempts. Please wait ${mins} minute${mins === 1 ? '' : 's'}.`,
      retryAfter: failCheckDev.resetInSeconds,
    }, 429);
  }

  // d) Device Multi-Email Abuse Protection (Max 2 distinct emails per 10 minutes)
  const multiEmailCheck = await checkDeviceEmailLockout(c.env.DB, deviceId, normalizedEmail, 2, 600);
  if (!multiEmailCheck.allowed) {
    const mins = Math.ceil(multiEmailCheck.resetInSeconds / 60);
    return c.json({
      success: false,
      code: 'DEVICE_MULTI_EMAIL_LOCKED',
      error: `Multiple email logins attempted on this device. Device locked for ${mins} minute${mins === 1 ? '' : 's'} for security.`,
      retryAfter: multiEmailCheck.resetInSeconds,
    }, 429);
  }

  // e) Cooldown per Normalized Email (60 seconds between OTP code dispatches)
  const emailCd = await checkRateLimit(c.env.DB, `cd:email:${normalizedEmail}`, 1, 60);
  if (!emailCd.allowed) {
    return c.json({
      success: false,
      code: 'TOO_MANY_REQUESTS',
      error: `Please wait ${emailCd.resetInSeconds}s before requesting another verification code.`,
      retryAfter: emailCd.resetInSeconds,
    }, 429);
  }

  // c) Cooldown per Device Identifier (60 seconds between OTP requests)
  const devCd = await checkRateLimit(c.env.DB, `cd:dev:${deviceId}`, 1, 60);
  if (!devCd.allowed) {
    return c.json({
      success: false,
      code: 'TOO_MANY_REQUESTS',
      error: `Please wait ${devCd.resetInSeconds}s before requesting another verification code.`,
      retryAfter: devCd.resetInSeconds,
    }, 429);
  }

  // d) Hourly Quota per Normalized Email (Max 5 code requests per hour)
  const emailHourly = await checkRateLimit(c.env.DB, `hr:email:${normalizedEmail}`, 5, 3600);
  if (!emailHourly.allowed) {
    const mins = Math.ceil(emailHourly.resetInSeconds / 60);
    return c.json({
      success: false,
      code: 'HOURLY_LIMIT_EXCEEDED',
      error: `Hourly verification code limit reached (max 5/hour). Please wait ${mins} minute${mins === 1 ? '' : 's'}.`,
      retryAfter: emailHourly.resetInSeconds,
    }, 429);
  }

  // e) Hourly Quota per Device Fingerprint (Max 5 code requests per hour)
  const devHourly = await checkRateLimit(c.env.DB, `hr:dev:${deviceId}`, 5, 3600);
  if (!devHourly.allowed) {
    const mins = Math.ceil(devHourly.resetInSeconds / 60);
    return c.json({
      success: false,
      code: 'HOURLY_LIMIT_EXCEEDED',
      error: `Device verification limit reached (max 5/hour). Please wait ${mins} minute${mins === 1 ? '' : 's'}.`,
      retryAfter: devHourly.resetInSeconds,
    }, 429);
  }

  // 5. Dispatch Email OTP via Clerk
  const publishableKey = c.env.CLERK_PUBLISHABLE_KEY || 'pk_live_Y2xlcmsuaHByaW1lLnh5eiQ';
  const jwtSecret = c.env.JWT_SECRET || 'hrsl_edge_auth_secret_k82m9q_2026';
  const pwd = await getDeterministicPassword(normalizedEmail, jwtSecret);

  try {
    // Attempt sign_in first
    const signInResp = await fetch('https://clerk.hprime.xyz/v1/client/sign_ins', {
      method: 'POST',
      headers: {
        'Authorization': `Bearer ${publishableKey}`,
        'Content-Type': 'application/x-www-form-urlencoded',
      },
      body: new URLSearchParams({ identifier: normalizedEmail }),
    });

    const signInAuth = signInResp.headers.get('authorization') || '';
    const signInData = (await signInResp.json()) as any;

    if (signInResp.ok && signInData?.response?.id) {
      const signInId = signInData.response.id;

      // Find the email_code factor and its email_address_id
      const factors = signInData?.response?.supported_first_factors || [];
      const emailFactor = factors.find((f: any) => f.strategy === 'email_code');
      const emailAddressId = emailFactor?.email_address_id || '';

      const prepParams: Record<string, string> = { strategy: 'email_code' };
      if (emailAddressId) {
        prepParams.email_address_id = emailAddressId;
      }

      // Request email_code
      const prepResp = await fetch(`https://clerk.hprime.xyz/v1/client/sign_ins/${signInId}/prepare_first_factor`, {
        method: 'POST',
        headers: {
          'Authorization': signInAuth || `Bearer ${publishableKey}`,
          'Content-Type': 'application/x-www-form-urlencoded',
        },
        body: new URLSearchParams(prepParams),
      });

      const prepAuth = prepResp.headers.get('authorization') || signInAuth;
      const prepData = (await prepResp.json()) as any;

      if (!prepResp.ok) {
        const err = prepData?.errors?.[0]?.long_message || prepData?.errors?.[0]?.message || 'Failed to dispatch verification email';
        return c.json({ success: false, code: 'CLERK_PREP_FAILED', error: err }, 400);
      }

      return c.json({
        success: true,
        mode: 'sign_in',
        clerkFlowId: signInId,
        clientAuth: prepAuth,
        message: `6-digit verification code sent to ${normalizedEmail}.`,
      });
    }

    // If sign_in fails because user not found in Clerk -> sign_up
    const signUpResp = await fetch('https://clerk.hprime.xyz/v1/client/sign_ups', {
      method: 'POST',
      headers: {
        'Authorization': `Bearer ${publishableKey}`,
        'Content-Type': 'application/x-www-form-urlencoded',
      },
      body: new URLSearchParams({ email_address: normalizedEmail, password: pwd }),
    });

    const signUpAuth = signUpResp.headers.get('authorization') || '';
    const signUpData = (await signUpResp.json()) as any;

    if (!signUpResp.ok) {
      const msg = signUpData?.errors?.[0]?.long_message || signUpData?.errors?.[0]?.message || 'Sign up initiation failed';
      return c.json({ success: false, code: 'CLERK_SIGNUP_FAILED', error: msg }, 400);
    }

    const signUpId = signUpData?.response?.id;
    if (!signUpId) {
      return c.json({ success: false, code: 'CLERK_ERROR', error: 'Clerk did not return sign up ID' }, 500);
    }

    // Trigger email OTP delivery
    const prepResp = await fetch(`https://clerk.hprime.xyz/v1/client/sign_ups/${signUpId}/prepare_verification`, {
      method: 'POST',
      headers: {
        'Authorization': signUpAuth || `Bearer ${publishableKey}`,
        'Content-Type': 'application/x-www-form-urlencoded',
      },
      body: new URLSearchParams({ strategy: 'email_code' }),
    });

    const prepAuth = prepResp.headers.get('authorization') || signUpAuth;
    const prepData = (await prepResp.json()) as any;

    if (!prepResp.ok) {
      const err = prepData?.errors?.[0]?.message || 'Failed to trigger verification email';
      return c.json({ success: false, code: 'CLERK_PREP_FAILED', error: err }, 400);
    }

    return c.json({
      success: true,
      mode: 'sign_up',
      clerkFlowId: signUpId,
      clientAuth: prepAuth,
      message: `6-digit verification code sent to ${normalizedEmail}.`,
    });
  } catch (err: any) {
    return c.json({ success: false, code: 'NETWORK_ERROR', error: err.message || 'Failed to contact Clerk' }, 502);
  }
});

// --------------------------------------------------------------------------
// POST /api/v1/auth/otp/verify
// Verifies the Clerk 6-digit OTP code, provisions session & binds hardware.
// --------------------------------------------------------------------------
authRouter.post('/otp/verify', async (c) => {
  if (!c.env.DB) {
    return c.json({ success: false, code: 'SERVER_MISCONFIG', error: 'Database not bound' }, 500);
  }

  let body: {
    email?: string;
    code?: string;
    deviceId?: string;
    deviceMeta?: string;
    mode?: 'sign_in' | 'sign_up';
    clerkFlowId?: string;
    clientAuth?: string;
  };

  try {
    body = await c.req.json();
  } catch {
    return c.json({ success: false, code: 'INVALID_PAYLOAD', error: 'Malformed JSON payload' }, 400);
  }

  const rawEmail = (body.email || '').trim().toLowerCase();
  const code = (body.code || '').trim();
  const deviceId = (body.deviceId || '').trim();
  const deviceMeta = (body.deviceMeta || '').trim();
  const mode = body.mode || (body.clerkFlowId?.startsWith('sia_') ? 'sign_in' : 'sign_up');
  const clerkFlowId = (body.clerkFlowId || '').trim();
  const clientAuth = (body.clientAuth || '').trim();

  if (!rawEmail || !code || !deviceId || !clerkFlowId) {
    return c.json({ success: false, code: 'MISSING_FIELDS', error: 'Email, code, deviceId, and clerkFlowId are required' }, 400);
  }

  const validation = validateAndNormalizeGmail(rawEmail);
  if (!validation.valid) {
    return c.json({
      success: false,
      code: 'INVALID_GMAIL',
      error: validation.error || 'Only authentic Google Gmail accounts (@gmail.com) are permitted.',
    }, 400);
  }

  const normalizedEmail = validation.normalized;

  // 1. Brute-Force Lockout Protection (Max 3 failed attempts per 10 minutes)
  const failCheck = await getFailedAttempts(c.env.DB, `otp:${normalizedEmail}`);
  if (failCheck.count >= 3) {
    const mins = Math.ceil(failCheck.resetInSeconds / 60);
    return c.json({
      success: false,
      code: 'TOO_MANY_FAILED_ATTEMPTS',
      error: `Too many incorrect attempts. For security, please wait ${mins} minute${mins === 1 ? '' : 's'} before trying again.`,
      retryAfter: failCheck.resetInSeconds,
    }, 429);
  }

  const failCheckDev = await getFailedAttempts(c.env.DB, `otp_dev:${deviceId}`);
  if (failCheckDev.count >= 3) {
    const mins = Math.ceil(failCheckDev.resetInSeconds / 60);
    return c.json({
      success: false,
      code: 'DEVICE_LOCKED',
      error: `Device temporarily locked due to repeated incorrect code attempts. Please wait ${mins} minute${mins === 1 ? '' : 's'}.`,
      retryAfter: failCheckDev.resetInSeconds,
    }, 429);
  }

  const publishableKey = c.env.CLERK_PUBLISHABLE_KEY || 'pk_live_Y2xlcmsuaHByaW1lLnh5eiQ';
  const authHeader = clientAuth ? clientAuth : `Bearer ${publishableKey}`;

  let isVerified = false;
  let clerkUserId = '';

  try {
    if (mode === 'sign_in') {
      const verifyResp = await fetch(`https://clerk.hprime.xyz/v1/client/sign_ins/${clerkFlowId}/attempt_first_factor`, {
        method: 'POST',
        headers: {
          'Authorization': authHeader,
          'Content-Type': 'application/x-www-form-urlencoded',
        },
        body: new URLSearchParams({ strategy: 'email_code', code }),
      });

      const verifyData = (await verifyResp.json()) as any;
      if (!verifyResp.ok) {
        const fails = await recordFailedAttempt(c.env.DB, `otp:${normalizedEmail}`, 600);
        const devFails = await recordFailedAttempt(c.env.DB, `otp_dev:${deviceId}`, 600);
        const maxFails = Math.max(fails, devFails);
        const remaining = Math.max(3 - maxFails, 0);
        const hint = remaining > 0 ? ` (${remaining} attempt${remaining === 1 ? '' : 's'} remaining)` : ' (Locked for 10 minutes)';
        const msg = (verifyData?.errors?.[0]?.long_message || verifyData?.errors?.[0]?.message || 'Verification failed') + hint;
        return c.json({ success: false, code: 'VERIFICATION_FAILED', error: msg }, 400);
      }

      if (verifyData?.response?.status === 'complete') {
        isVerified = true;
        clerkUserId = verifyData?.response?.user_data?.id || '';
      }
    } else {
      const verifyResp = await fetch(`https://clerk.hprime.xyz/v1/client/sign_ups/${clerkFlowId}/attempt_verification`, {
        method: 'POST',
        headers: {
          'Authorization': authHeader,
          'Content-Type': 'application/x-www-form-urlencoded',
        },
        body: new URLSearchParams({ strategy: 'email_code', code }),
      });

      const verifyData = (await verifyResp.json()) as any;
      if (!verifyResp.ok) {
        const fails = await recordFailedAttempt(c.env.DB, `otp:${normalizedEmail}`, 600);
        const devFails = await recordFailedAttempt(c.env.DB, `otp_dev:${deviceId}`, 600);
        const maxFails = Math.max(fails, devFails);
        const remaining = Math.max(3 - maxFails, 0);
        const hint = remaining > 0 ? ` (${remaining} attempt${remaining === 1 ? '' : 's'} remaining)` : ' (Locked for 10 minutes)';
        const msg = (verifyData?.errors?.[0]?.long_message || verifyData?.errors?.[0]?.message || 'Verification failed') + hint;
        return c.json({ success: false, code: 'VERIFICATION_FAILED', error: msg }, 400);
      }

      const status = verifyData?.response?.status;
      if (status === 'complete' || verifyData?.response?.verifications?.email_address?.status === 'verified') {
        isVerified = true;
        clerkUserId = verifyData?.response?.created_user_id || '';
      }
    }
  } catch (err: any) {
    return c.json({ success: false, code: 'CLERK_ERROR', error: err.message || 'Failed to verify code with Clerk' }, 502);
  }

  if (!isVerified) {
    const fails = await recordFailedAttempt(c.env.DB, `otp:${normalizedEmail}`, 600);
    const devFails = await recordFailedAttempt(c.env.DB, `otp_dev:${deviceId}`, 600);
    const maxFails = Math.max(fails, devFails);
    const remaining = Math.max(3 - maxFails, 0);
    const hint = remaining > 0 ? ` (${remaining} attempt${remaining === 1 ? '' : 's'} remaining)` : ' (Locked for 10 minutes)';
    return c.json({ success: false, code: 'INVALID_CODE', error: `The 6-digit verification code is incorrect or expired${hint}.` }, 400);
  }

  // OTP verified! Clear any prior failed attempt count & device multi-email tracking
  await clearFailedAttempts(c.env.DB, `otp:${normalizedEmail}`);
  await clearFailedAttempts(c.env.DB, `otp_dev:${deviceId}`);
  await c.env.DB.prepare('DELETE FROM kv_store WHERE key IN (?, ?)').bind(`track:dev_emails:${deviceId}`, `lock:dev_multi:${deviceId}`).run();

  // OTP verified! Manage D1 user and device sessions
  const now = Date.now();
  const SEVEN_DAYS_SEC = 7 * 24 * 60 * 60; // 7-day shortened session token lifetime

  let user = await c.env.DB.prepare(
    'SELECT * FROM users WHERE email = ? OR notes LIKE ?'
  )
    .bind(normalizedEmail, `%email:${normalizedEmail}%`)
    .first<UserRecord & { email?: string; clerk_id?: string }>();

  let expiresAt: number | null = null;
  let userRole = 'vip';
  let userId: number;
  let userKey: string;

  if (!user) {
    // 1. Check if this physical device is associated with any banned account (Ban Evasion Protection)
    const bannedDeviceUser = await c.env.DB.prepare(
      'SELECT id, email FROM users WHERE device_id = ? AND status = "banned" LIMIT 1'
    )
      .bind(deviceId)
      .first<{ id: number; email: string }>();

    if (bannedDeviceUser) {
      return c.json({
        success: false,
        code: 'DEVICE_BANNED',
        error: 'This device is restricted from creating accounts due to policy violations.',
      }, 403);
    }

    expiresAt = null;
    userKey = `HRSL-VIP-${crypto.randomUUID().slice(0, 8).toUpperCase()}`;
    const notes = `email:${normalizedEmail}|clerk:${clerkUserId}`;

    const insertResult = await c.env.DB.prepare(
      'INSERT INTO users (license_key, email, clerk_id, device_id, status, role, expires_at, created_at, last_active, notes) VALUES (?, ?, ?, ?, "active", "vip", NULL, ?, ?, ?)'
    )
      .bind(userKey, normalizedEmail, clerkUserId, deviceId, now, now, notes)
      .run();

    userId = Number(insertResult.meta.last_row_id);
  } else {
    // Existing user login
    if (user.status === 'banned') {
      return c.json({ success: false, code: 'ACCOUNT_BANNED', error: 'This account has been suspended.' }, 403);
    }

    userId = user.id;
    userKey = user.license_key;
    expiresAt = null;
    userRole = user.role || 'vip';

    await c.env.DB.prepare(
      'UPDATE users SET device_id = ?, last_active = ?, email = COALESCE(email, ?), expires_at = NULL WHERE id = ?'
    )
      .bind(deviceId, now, normalizedEmail, user.id)
      .run();
  }

  // Session Token Generation & Device Session Management
  const secret = c.env.JWT_SECRET || 'hrsl_edge_auth_secret_k82m9q_2026';
  const nowSec = Math.floor(now / 1000);
  const expSec = nowSec + SEVEN_DAYS_SEC;

  const sessionId = crypto.randomUUID();
  const tokenPayload = {
    sub: String(userId),
    sid: sessionId,
    key: userKey,
    dev: deviceId,
    email: normalizedEmail,
    role: userRole,
    exp: expSec,
    iat: nowSec,
  };

  const token = await sign(tokenPayload, secret);

  // Store active session in device_sessions
  const tokenHashBuf = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token));
  const tokenHash = Array.from(new Uint8Array(tokenHashBuf)).map(b => b.toString(16).padStart(2, '0')).join('');

  // Revoke previous sessions on this device
  await c.env.DB.prepare('UPDATE device_sessions SET status = "revoked" WHERE device_id = ?')
    .bind(deviceId)
    .run();

  // Insert active session
  await c.env.DB.prepare(
    'INSERT INTO device_sessions (user_id, email, device_id, device_meta, session_token_hash, status, created_at, last_active, expires_at) VALUES (?, ?, ?, ?, ?, "active", ?, ?, ?)'
  )
    .bind(userId, normalizedEmail, deviceId, deviceMeta || null, tokenHash, now, now, now + (SEVEN_DAYS_SEC * 1000))
    .run();

  return c.json({
    success: true,
    token,
    role: userRole,
    expiresAt,
    email: normalizedEmail,
    message: 'Welcome! Authenticated successfully.',
  });
});
