import { Hono, Context, Next } from 'hono';
import { cors } from 'hono/cors';
import { logger } from 'hono/logger';
import { timing } from 'hono/timing';
import { verify } from 'hono/jwt';
import { Bindings } from './types';
import { streamRouter } from './routes/stream';
import { feedRouter } from './routes/feed';
import { pipelineRouter } from './routes/pipeline';
import { imdbRouter } from './routes/imdb';
import { authRouter } from './routes/auth';
import { adminRouter } from './routes/admin';
import { scraperRouter } from './routes/scrapers';
import { pluginRouter } from './routes/plugins';
import { subtitleRouter } from './routes/subtitles';
import { fetchViaProxy } from './proxy/tunnel';
import { runProxyHealthCheck } from './proxy/checker';
import { D1KVAdapter, D1StreamStore } from './db/d1kv';

const app = new Hono<{ Bindings: Bindings }>();

// Middlewares
app.use('*', logger());
app.use('*', timing());
app.use(
  '*',
  cors({
    origin: '*',
    allowMethods: ['GET', 'POST', 'OPTIONS'],
    allowHeaders: [
      'Content-Type',
      'Authorization',
      'X-App-Signature',
      'X-App-Timestamp',
      'X-Device-Id',
      'X-Session-Token',
    ],
  })
);

// --------------------------------------------------------------------------
// Content Gatekeeper Middleware
// Enforces that all media streaming and dynamic recipes REQUIRE a valid,
// active, hardware-bound session token issued to an unbanned user.
// --------------------------------------------------------------------------
const requireSessionToken = async (c: Context<{ Bindings: Bindings }>, next: Next) => {
  const authHeader = c.req.header('Authorization');
  const token = authHeader?.startsWith('Bearer ')
    ? authHeader.substring(7)
    : (c.req.header('X-Session-Token') || '').trim();
  const deviceId = (c.req.header('X-Device-Id') || '').trim();

  if (!token) {
    return c.json({
      success: false,
      code: 'UNAUTHORIZED',
      error: 'Access denied: Active VIP session token required to stream content.',
    }, 401);
  }

  const secret = c.env.JWT_SECRET || 'hrsl_edge_auth_secret_k82m9q_2026';
  let payload: { sub?: string; key?: string; dev?: string; role?: string; exp?: number };

  try {
    payload = (await verify(token, secret, 'HS256')) as unknown as typeof payload;
  } catch {
    return c.json({
      success: false,
      code: 'TOKEN_INVALID',
      error: 'Session token signature invalid or expired. Please re-authenticate.',
    }, 401);
  }

  const nowSec = Math.floor(Date.now() / 1000);
  if (payload.exp && payload.exp < nowSec) {
    return c.json({
      success: false,
      code: 'TOKEN_EXPIRED',
      error: 'Session token has expired. Please re-authenticate.',
    }, 401);
  }

  if (deviceId && payload.dev && payload.dev !== deviceId) {
    return c.json({
      success: false,
      code: 'DEVICE_MISMATCH',
      error: 'Hardware signature mismatch: This session token is bound to another device.',
    }, 403);
  }

  // Real-time D1 revocation check
  if (c.env.DB && payload.key) {
    const user = await c.env.DB.prepare(
      'SELECT status FROM users WHERE license_key = ?'
    )
      .bind(payload.key)
      .first<{ status: string }>();

    if (user && user.status === 'banned') {
      return c.json({
        success: false,
        code: 'ACCOUNT_BANNED',
        error: 'This account has been suspended or revoked by administration.',
      }, 403);
    }
  }

  await next();
};

app.use('/api/v1/stream/*', requireSessionToken);
app.use('/api/v1/pipeline/*', requireSessionToken);
app.use('/api/v1/feed/*', requireSessionToken);
app.use('/api/v1/scrapers/*', requireSessionToken);
app.use('/api/v1/plugins/*', requireSessionToken);
app.use('/api/v1/subtitles/*', requireSessionToken);

// Optional API Secret check for unauthenticated routes
app.use('/api/*', async (c, next) => {
  if (
    c.req.path.startsWith('/api/v1/auth/') ||
    c.req.path.startsWith('/api/v1/stream/') ||
    c.req.path.startsWith('/api/v1/pipeline/') ||
    c.req.path.startsWith('/api/v1/feed/') ||
    c.req.path.startsWith('/api/v1/imdb/') ||
    c.req.path.startsWith('/api/v1/scrapers/') ||
    c.req.path.startsWith('/api/v1/plugins/') ||
    c.req.path.startsWith('/api/v1/subtitles/') ||
    c.req.path.startsWith('/api/v1/admin/')
  ) {
    return await next();
  }
  if (c.env.API_SECRET) {
    const authHeader = c.req.header('Authorization');
    const expected = `Bearer ${c.env.API_SECRET}`;
    if (authHeader !== expected) {
      return c.json({ error: 'Unauthorized' }, 401);
    }
  }
  await next();
});

// Protect all admin endpoints with bearer token
app.use('/api/v1/admin/*', async (c, next) => {
  const authHeader = c.req.header('Authorization');
  const expected = `Bearer ${c.env.ADMIN_SECRET || c.env.API_SECRET || 'hrsl_admin_sec_2026'}`;
  if (authHeader !== expected) {
    return c.json({ error: 'Unauthorized admin access' }, 401);
  }
  await next();
});

// Health check
app.get('/health', (c) => {
  return c.json({
    status: 'healthy',
    timestamp: Date.now(),
    environment: c.env.ENVIRONMENT || 'development',
    version: c.env.API_VERSION || 'v1',
    storage: c.env.DB ? 'D1 (Serverless SQLite)' : 'KV',
  });
});

// Admin manual proxy refresh endpoint
app.get('/api/v1/admin/refresh-proxies', async (c) => {
  const d1kv = c.env.DB ? new D1KVAdapter(c.env.DB) : undefined;
  const result = await runProxyHealthCheck(d1kv, c.env.STREAM_CACHE);
  return c.json({
    success: true,
    result,
  });
});

// Admin manual cache purge endpoint
app.get('/api/v1/admin/purge-expired', async (c) => {
  if (!c.env.DB) {
    return c.json({ error: 'D1 database not configured' }, 400);
  }
  const result = await D1StreamStore.purgeExpired(c.env.DB);
  return c.json({
    success: true,
    result,
  });
});

// Debug endpoint to inspect proxy tunnel execution directly
app.get('/api/v1/admin/test-proxy-direct', async (c) => {
  const testProxy = { host: '116.202.172.187', port: 11000 };
  try {
    const resp = await fetchViaProxy(testProxy, {
      method: 'GET',
      url: 'https://api3.aoneroom.com/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=4516404531735022304&page=1&perPage=1',
      headers: {
        'user-agent': 'com.community.mbox.in/50020042',
        accept: 'application/json',
      },
      timeoutMs: 5000,
    });
    return c.json({ success: true, status: resp.status, headers: resp.headers, bodyPreview: resp.body.slice(0, 300) });
  } catch (e: unknown) {
    const err = e as Error;
    return c.json({ success: false, error: err.message, stack: err.stack });
  }
});

// Routes
app.route('/api/v1/auth', authRouter);
app.route('/api/v1/admin', adminRouter);
app.route('/api/v1/stream', streamRouter);
app.route('/api/v1/pipeline', pipelineRouter);
app.route('/api/v1/feed', feedRouter);
app.route('/api/v1/imdb', imdbRouter);
app.route('/api/v1/scrapers', scraperRouter);
app.route('/api/v1/plugins', pluginRouter);
app.route('/api/v1/subtitles', subtitleRouter);

// Fallbacks
app.notFound((c) => c.json({ error: 'Route not found' }, 404));
app.onError((err, c) => {
  console.error('Unhandled Worker error:', err);
  return c.json(
    {
      error: 'Internal Server Error',
      message: c.env.ENVIRONMENT === 'production' ? 'An unexpected error occurred.' : err.message,
    },
    500
  );
});

export default {
  fetch: app.fetch,
  async scheduled(event: ScheduledEvent, env: Bindings, ctx: ExecutionContext) {
    ctx.waitUntil(
      (async () => {
        // 1. Purge expired streams and run proxy health check
        if (env.DB) await D1StreamStore.purgeExpired(env.DB);
        const d1kv = env.DB ? new D1KVAdapter(env.DB) : undefined;
        await runProxyHealthCheck(d1kv, env.STREAM_CACHE);

        // 2. Render Keepalive Ping: Pings hrsl1.onrender.com every 10m to prevent free tier spin-down
        try {
          await fetch('https://hrsl1.onrender.com/api/cookie', {
            headers: { 'User-Agent': 'HRSL-Worker-KeepAlive/1.0' },
            signal: AbortSignal.timeout(10000),
          });
        } catch (e) {
          console.warn('Render keepalive ping failed:', e);
        }
      })()
    );
  },
};
