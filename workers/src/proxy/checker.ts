import { ProxyEntry, ProxyManager } from './manager';
import { probeConnect } from './tunnel';
import type { D1KVAdapter } from '../db/d1kv';

export interface HealthCheckResult {
  totalScraped: number;
  testedCount: number;
  liveProxies: ProxyEntry[];
  durationMs: number;
}

export async function runProxyHealthCheck(
  d1kv?: D1KVAdapter,
  kv?: KVNamespace
): Promise<HealthCheckResult> {
  const start = Date.now();
  console.log('[Cron] Starting Webshare background proxy health check...');

  const proxyManager = new ProxyManager();
  const candidates = await proxyManager.getProxies(d1kv, kv);

  // Filter out GB and EU countries that are geo-blocked by MovieBox CloudFront
  const filtered = candidates.filter(
    (p) => p.country !== 'GB' && p.country !== 'DE'
  );

  const probeTarget = 'apig.inmoviebox.com';
  const results = await Promise.allSettled(
    filtered.map(async (proxy) => {
      const ok = await probeConnect(proxy, probeTarget, 443, 2000);
      return { proxy, ok };
    })
  );

  const liveProxies: ProxyEntry[] = [];
  for (const r of results) {
    if (r.status === 'fulfilled' && r.value.ok) {
      liveProxies.push(r.value.proxy);
    }
  }

  console.log(
    `[Cron] Webshare health check complete: tested ${filtered.length}, found ${liveProxies.length} live CONNECT proxies in ${Date.now() - start}ms`
  );

  const toStore = liveProxies.length > 0 ? liveProxies : filtered.slice(0, 3);
  const newJson = JSON.stringify(toStore);

  if (d1kv) {
    try {
      const existing = await d1kv.get<string>('LIVE_PROXIES', 'text');
      if (existing !== newJson) {
        await d1kv.put('LIVE_PROXIES', newJson, {
          expirationTtl: 86400, // 24 hours
        });
        console.log('[Cron] LIVE_PROXIES updated in D1');
      } else {
        console.log('[Cron] LIVE_PROXIES unchanged, skipped D1 write');
      }
    } catch {
      await d1kv.put('LIVE_PROXIES', newJson, {
        expirationTtl: 86400,
      });
    }
  } else if (kv) {
    try {
      const existing = await kv.get('LIVE_PROXIES', 'text');
      if (existing !== newJson) {
        await kv.put('LIVE_PROXIES', newJson, {
          expirationTtl: 86400, // 24 hours
        });
        console.log('[Cron] LIVE_PROXIES updated in KV');
      } else {
        console.log('[Cron] LIVE_PROXIES unchanged, skipped KV write');
      }
    } catch {
      await kv.put('LIVE_PROXIES', newJson, {
        expirationTtl: 86400,
      });
    }
  }

  return {
    totalScraped: candidates.length,
    testedCount: filtered.length,
    liveProxies,
    durationMs: Date.now() - start,
  };
}
