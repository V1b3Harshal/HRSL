import { Hono } from 'hono';
import { Bindings } from '../types';

export const adminRouter = new Hono<{ Bindings: Bindings }>();

function timingSafeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  }
  return diff === 0;
}

// Protect all routes under adminRouter with fail-closed authentication
adminRouter.use('*', async (c, next) => {
  const adminSecret = c.env.ADMIN_SECRET || c.env.API_SECRET;
  if (!adminSecret) {
    return c.json({ error: 'Server misconfiguration: ADMIN_SECRET environment variable is required' }, 500);
  }
  const authHeader = c.req.header('Authorization');
  const expected = `Bearer ${adminSecret}`;
  if (!authHeader || !timingSafeEqual(authHeader, expected)) {
    return c.json({ error: 'Unauthorized admin access' }, 401);
  }
  await next();
});

// Helper to generate secure random uppercase alphanumeric key
function generateLicenseKey(prefix = 'HRSL'): string {
  const chars = '23456789ABCDEFGHJKLMNPQRSTUVWXYZ'; // Exclude confusing chars 0, O, 1, I
  const randomBytes = new Uint8Array(12);
  crypto.getRandomValues(randomBytes);

  let part1 = '';
  let part2 = '';
  let part3 = '';

  for (let i = 0; i < 4; i++) part1 += chars[randomBytes[i] % chars.length];
  for (let i = 4; i < 8; i++) part2 += chars[randomBytes[i] % chars.length];
  for (let i = 8; i < 12; i++) part3 += chars[randomBytes[i] % chars.length];

  return `${prefix}-${part1}-${part2}-${part3}`;
}

// --------------------------------------------------------------------------
// POST /api/v1/admin/generate-keys
// Generates one or more license keys and saves them in D1.
// --------------------------------------------------------------------------
adminRouter.post('/generate-keys', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: {
    count?: number;
    role?: string;
    durationDays?: number;
    notes?: string;
    prefix?: string;
  } = {};

  try {
    body = await c.req.json();
  } catch {
    // defaults
  }

  const count = Math.min(Math.max(body.count || 1, 1), 100);
  const role = body.role || 'user';
  const notes = body.notes || null;
  const prefix = body.prefix || (role === 'vip' ? 'HRSL-VIP' : 'HRSL');
  const durationDays = body.durationDays;
  const now = Date.now();
  const expiresAt = durationDays && durationDays > 0 ? now + (durationDays * 86400000) : null;

  const generatedKeys: Array<{
    licenseKey: string;
    role: string;
    expiresAt: number | null;
    notes: string | null;
  }> = [];

  const statements = [];

  for (let i = 0; i < count; i++) {
    const key = generateLicenseKey(prefix);
    generatedKeys.push({
      licenseKey: key,
      role,
      expiresAt,
      notes,
    });

    statements.push(
      c.env.DB.prepare(
        'INSERT INTO users (license_key, role, expires_at, created_at, notes) VALUES (?, ?, ?, ?, ?)'
      ).bind(key, role, expiresAt, now, notes)
    );
  }

  await c.env.DB.batch(statements);

  return c.json({
    success: true,
    count: generatedKeys.length,
    keys: generatedKeys,
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/ban
// Blacklists a device or bans a license key.
// --------------------------------------------------------------------------
adminRouter.post('/ban', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: { licenseKey?: string; deviceId?: string; reason?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: 'Malformed JSON' }, 400);
  }

  const licenseKey = body.licenseKey?.trim().toUpperCase();
  const deviceId = body.deviceId?.trim();
  const reason = body.reason?.trim() || 'Administrative policy ban';
  const now = Date.now();

  let affectedDevice: string | null = deviceId || null;

  if (licenseKey) {
    // 1. Fetch user to locate bound device if any
    const user = await c.env.DB.prepare(
      'SELECT device_id FROM users WHERE license_key = ?'
    )
      .bind(licenseKey)
      .first<{ device_id: string | null }>();

    if (user?.device_id) {
      affectedDevice = user.device_id;
    }

    // 2. Mark user status as banned
    await c.env.DB.prepare(
      "UPDATE users SET status = 'banned' WHERE license_key = ?"
    )
      .bind(licenseKey)
      .run();
  }

  if (affectedDevice) {
    // 3. Blacklist device
    await c.env.DB.prepare(
      'INSERT INTO blacklisted_devices (device_id, reason, banned_at) VALUES (?, ?, ?) ON CONFLICT(device_id) DO UPDATE SET reason = excluded.reason, banned_at = excluded.banned_at'
    )
      .bind(affectedDevice, reason, now)
      .run();

    // 4. Ban any user attached to this device
    await c.env.DB.prepare(
      "UPDATE users SET status = 'banned' WHERE device_id = ?"
    )
      .bind(affectedDevice)
      .run();
  }

  return c.json({
    success: true,
    message: 'Entity banned successfully',
    bannedKey: licenseKey || null,
    bannedDevice: affectedDevice || null,
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/unban
// Unbans a license key or removes a device from blacklist.
// --------------------------------------------------------------------------
adminRouter.post('/unban', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: { licenseKey?: string; deviceId?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: 'Malformed JSON' }, 400);
  }

  const licenseKey = body.licenseKey?.trim().toUpperCase();
  const deviceId = body.deviceId?.trim();

  if (licenseKey) {
    await c.env.DB.prepare(
      "UPDATE users SET status = 'active' WHERE license_key = ?"
    )
      .bind(licenseKey)
      .run();
  }

  if (deviceId) {
    await c.env.DB.prepare(
      'DELETE FROM blacklisted_devices WHERE device_id = ?'
    )
      .bind(deviceId)
      .run();

    await c.env.DB.prepare(
      "UPDATE users SET status = 'active' WHERE device_id = ?"
    )
      .bind(deviceId)
      .run();
  }

  return c.json({
    success: true,
    message: 'Entity unbanned successfully',
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/reset-device
// Clears device_id binding on a key so the user can activate on a new device.
// --------------------------------------------------------------------------
adminRouter.post('/reset-device', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: { licenseKey?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: 'Malformed JSON' }, 400);
  }

  const licenseKey = body.licenseKey?.trim().toUpperCase();
  if (!licenseKey) {
    return c.json({ error: 'licenseKey required' }, 400);
  }

  const res = await c.env.DB.prepare(
    'UPDATE users SET device_id = NULL WHERE license_key = ?'
  )
    .bind(licenseKey)
    .run();

  return c.json({
    success: true,
    message: 'Device unbind completed',
    changes: res.meta.changes,
  });
});

// --------------------------------------------------------------------------
// GET /api/v1/admin/users
// Lists all users and blacklisted devices for admin dashboard/monitoring.
// --------------------------------------------------------------------------
adminRouter.get('/users', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  const users = await c.env.DB.prepare(
    'SELECT id, license_key, device_id, status, role, expires_at, created_at, last_active, notes FROM users ORDER BY created_at DESC LIMIT 100'
  ).all();

  const blacklisted = await c.env.DB.prepare(
    'SELECT * FROM blacklisted_devices ORDER BY banned_at DESC LIMIT 100'
  ).all();

  return c.json({
    success: true,
    users: users.results,
    blacklisted: blacklisted.results,
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/delete-user
// Permanently removes a user record from D1.
// --------------------------------------------------------------------------
adminRouter.post('/delete-user', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: { id?: number; licenseKey?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: 'Invalid JSON' }, 400);
  }

  const id = body.id;
  const licenseKey = body.licenseKey?.trim().toUpperCase();

  if (!id && !licenseKey) {
    return c.json({ error: 'Either id or licenseKey is required' }, 400);
  }

  let res;
  if (id) {
    res = await c.env.DB.prepare('DELETE FROM users WHERE id = ?').bind(id).run();
  } else {
    res = await c.env.DB.prepare('DELETE FROM users WHERE license_key = ?').bind(licenseKey).run();
  }

  return c.json({
    success: true,
    message: `User deleted successfully (${res.meta.changes} record removed)`,
    changes: res.meta.changes,
  });
});

// --------------------------------------------------------------------------
// GET /api/v1/admin/overview
// Returns system switches, counts, and active sessions.
// --------------------------------------------------------------------------
adminRouter.get('/overview', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  const sysConfig = await c.env.DB.prepare('SELECT key, value FROM system_config').all<{ key: string; value: string }>();
  const configObj: Record<string, string> = {};
  for (const row of sysConfig.results || []) {
    configObj[row.key] = row.value;
  }

  const userStats = await c.env.DB.prepare('SELECT COUNT(*) as totalUsers FROM users').first<{ totalUsers: number }>();
  const activeSessions = await c.env.DB.prepare('SELECT COUNT(*) as activeSessions FROM device_sessions WHERE status = "active"').first<{ activeSessions: number }>();
  const bannedDevices = await c.env.DB.prepare('SELECT COUNT(*) as bannedDevices FROM blacklisted_devices').first<{ bannedDevices: number }>();

  return c.json({
    success: true,
    config: {
      signupsEnabled: configObj['signups_enabled'] === '1',
      signinsEnabled: configObj['signins_enabled'] === '1',
      maintenanceMode: configObj['maintenance_mode'] === '1',
    },
    stats: {
      totalUsers: userStats?.totalUsers || 0,
      activeSessions: activeSessions?.activeSessions || 0,
      bannedDevices: bannedDevices?.bannedDevices || 0,
    },
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/toggle
// Toggles signups_enabled, signins_enabled, or maintenance_mode.
// --------------------------------------------------------------------------
adminRouter.post('/toggle', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: { key?: string; value?: string | boolean };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: 'Invalid JSON' }, 400);
  }

  const key = (body.key || '').trim();
  const rawVal = body.value;
  const strVal = rawVal === true || rawVal === '1' || (rawVal as any) === 1 ? '1' : '0';

  const allowedKeys = ['signups_enabled', 'signins_enabled', 'maintenance_mode'];
  if (!allowedKeys.includes(key)) {
    return c.json({ error: `Invalid toggle key. Allowed: ${allowedKeys.join(', ')}` }, 400);
  }

  await c.env.DB.prepare(
    'INSERT INTO system_config (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at'
  )
    .bind(key, strVal, Date.now())
    .run();

  return c.json({
    success: true,
    key,
    enabled: strVal === '1',
    message: `${key} updated to ${strVal === '1' ? 'ENABLED' : 'DISABLED'}`,
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/revoke-user
// Immediately revokes all active device sessions for a user or email.
// --------------------------------------------------------------------------
adminRouter.post('/revoke-user', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: { email?: string; userId?: number };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: 'Invalid JSON' }, 400);
  }

  const email = (body.email || '').trim().toLowerCase();
  const userId = body.userId;

  if (!email && !userId) {
    return c.json({ error: 'Either email or userId is required' }, 400);
  }

  let res;
  if (email) {
    res = await c.env.DB.prepare('UPDATE device_sessions SET status = "revoked" WHERE email = ? AND status = "active"')
      .bind(email)
      .run();
  } else {
    res = await c.env.DB.prepare('UPDATE device_sessions SET status = "revoked" WHERE user_id = ? AND status = "active"')
      .bind(userId)
      .run();
  }

  return c.json({
    success: true,
    message: `Revoked ${res.meta.changes} active session(s)`,
    changes: res.meta.changes,
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/unexpire-all
// Sets expires_at = NULL across all users and device sessions for permanent access.
// --------------------------------------------------------------------------
adminRouter.post('/unexpire-all', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  const resUsers = await c.env.DB.prepare('UPDATE users SET expires_at = NULL').run();
  const resSessions = await c.env.DB.prepare('UPDATE device_sessions SET expires_at = NULL').run();
  return c.json({
    success: true,
    message: `Updated ${resUsers.meta.changes} user(s) and ${resSessions.meta.changes} session(s) to permanent without expiration`,
    userChanges: resUsers.meta.changes,
    sessionChanges: resSessions.meta.changes,
  });
});

// --------------------------------------------------------------------------
// POST /api/v1/admin/sql
// Secure administrative SQL execution endpoint.
// --------------------------------------------------------------------------
adminRouter.post('/sql', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'Database not bound' }, 500);
  }

  let body: { query?: string; params?: any[] };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: 'Malformed JSON' }, 400);
  }

  const query = (body.query || '').trim();
  if (!query) {
    return c.json({ error: 'Query required' }, 400);
  }

  const params = body.params || [];
  try {
    const stmt = c.env.DB.prepare(query).bind(...params);
    if (query.toUpperCase().startsWith('SELECT')) {
      const results = await stmt.all();
      return c.json({ success: true, results: results.results, meta: results.meta });
    } else {
      const res = await stmt.run();
      return c.json({ success: true, changes: res.meta.changes, meta: res.meta });
    }
  } catch (err: any) {
    return c.json({ success: false, error: err.message }, 500);
  }
});
