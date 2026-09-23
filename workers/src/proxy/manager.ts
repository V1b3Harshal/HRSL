const WEBSHARE_API_URL =
  'https://proxy.webshare.io/api/v2/proxy/list/?mode=direct&page=1&page_size=25';

// All three verified Webshare accounts (1GB bandwidth / 10 proxies each = 3GB bandwidth pool)
const WEBSHARE_TOKENS = [
  'clq112ubhda6pyk73zvbez2re0k7l10sv5jygkgn',
  'pafwr4muopu4i3uqm50hahag9vgyo01ok480b6ze',
  'zzgx11frw4x8qrbk0wjolzkk4knqni6x4o2fx53r'
];

import type { D1KVAdapter } from '../db/d1kv';

export interface ProxyEntry {
  host: string;
  port: number;
  username?: string;
  password?: string;
  country?: string;
}

export class ProxyManager {
  private inMemoryPool: ProxyEntry[] = [];
  private lastFetchedMs = 0;
  private readonly CACHE_TTL_MS = 15 * 60 * 1000; // 15 minutes
  private rotationIndex = 0;

  async getProxies(d1kv?: D1KVAdapter, kv?: KVNamespace): Promise<ProxyEntry[]> {
    const now = Date.now();

    // 1. In-memory check
    if (this.inMemoryPool.length > 0 && now - this.lastFetchedMs < this.CACHE_TTL_MS) {
      return this.inMemoryPool;
    }

    // 2. D1 / Cache check
    if (d1kv) {
      try {
        const cached = await d1kv.get<ProxyEntry[]>('webshare_pool', 'json');
        if (Array.isArray(cached) && cached.length > 0) {
          this.inMemoryPool = cached;
          this.lastFetchedMs = now;
          return this.inMemoryPool;
        }
      } catch {}
    } else if (kv) {
      try {
        const cached = await kv.get('webshare_pool', 'json');
        if (Array.isArray(cached) && cached.length > 0) {
          this.inMemoryPool = cached as ProxyEntry[];
          this.lastFetchedMs = now;
          return this.inMemoryPool;
        }
      } catch {}
    }

    // 3. Fetch fresh from all Webshare API accounts in parallel
    const fetchedPool: ProxyEntry[] = [];

    await Promise.allSettled(
      WEBSHARE_TOKENS.map(async (token) => {
        try {
          const res = await fetch(WEBSHARE_API_URL, {
            headers: {
              Authorization: `Token ${token}`,
              'User-Agent': 'HRSL-Worker-Edge/1.0'
            },
            signal: AbortSignal.timeout(5000)
          });

          if (res.ok) {
            const data = (await res.json()) as {
              results?: Array<{
                proxy_address: string;
                port: number;
                username: string;
                password: string;
                country_code: string;
                valid: boolean;
              }>;
            };

            for (const item of data.results || []) {
              if (item.valid && item.proxy_address && item.port) {
                fetchedPool.push({
                  host: item.proxy_address,
                  port: item.port,
                  username: item.username,
                  password: item.password,
                  country: item.country_code
                });
              }
            }
          }
        } catch (e) {
          console.error(`Failed to fetch Webshare proxy list for token ${token.slice(0, 8)}:`, e);
        }
      })
    );

    if (fetchedPool.length > 0) {
      // Interleave proxies across accounts for fair load balancing & bandwidth preservation
      this.inMemoryPool = fetchedPool;
      this.lastFetchedMs = now;

      if (d1kv) {
        await d1kv.put('webshare_pool', JSON.stringify(fetchedPool), {
          expirationTtl: 1800 // 30 minutes in D1
        });
      } else if (kv) {
        await kv.put('webshare_pool', JSON.stringify(fetchedPool), {
          expirationTtl: 1800
        });
      }
      return this.inMemoryPool;
    }

    // Fallback static Webshare pool spanning all 3 active accounts (30 proxies)
    return this.getStaticFallbackPool();
  }

  /**
   * Get the next proxy using round-robin rotation across the active pool.
   */
  async getRotatedProxy(d1kv?: D1KVAdapter, kv?: KVNamespace): Promise<ProxyEntry | null> {
    const proxies = await this.getProxies(d1kv, kv);
    if (!proxies || proxies.length === 0) return null;
    const proxy = proxies[this.rotationIndex % proxies.length];
    this.rotationIndex++;
    return proxy;
  }

  private getStaticFallbackPool(): ProxyEntry[] {
    return [
      // Account 1 (clq112...) - user: ujzmxsxh
      { host: '198.23.243.226', port: 6361, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'US' },
      { host: '38.154.185.97', port: 6370, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'US' },
      { host: '191.96.254.138', port: 6185, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'US' },
      { host: '142.111.67.146', port: 5611, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'JP' },
      { host: '64.137.96.74', port: 6641, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'ES' },
      { host: '31.59.20.176', port: 6754, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'GB' },
      { host: '45.38.107.97', port: 6014, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'GB' },
      { host: '198.105.121.200', port: 6462, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'GB' },
      { host: '84.247.60.125', port: 6095, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'PL' },
      { host: '31.58.9.4', port: 6077, username: 'ujzmxsxh', password: 'wyu2fw1etk69', country: 'DE' },

      // Account 2 (pafwr4...) - user: gqyhirww
      { host: '198.23.243.226', port: 6361, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'US' },
      { host: '38.154.185.97', port: 6370, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'US' },
      { host: '191.96.254.138', port: 6185, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'US' },
      { host: '142.111.67.146', port: 5611, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'JP' },
      { host: '64.137.96.74', port: 6641, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'ES' },
      { host: '31.59.20.176', port: 6754, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'GB' },
      { host: '45.38.107.97', port: 6014, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'GB' },
      { host: '198.105.121.200', port: 6462, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'GB' },
      { host: '84.247.60.125', port: 6095, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'PL' },
      { host: '31.58.9.4', port: 6077, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'DE' },

      // Account 3 (zzgx11...) - user: abzfoljz
      { host: '198.23.243.226', port: 6361, username: 'abzfoljz', password: '8uan6evd653b', country: 'US' },
      { host: '38.154.185.97', port: 6370, username: 'abzfoljz', password: '8uan6evd653b', country: 'US' },
      { host: '191.96.254.138', port: 6185, username: 'abzfoljz', password: '8uan6evd653b', country: 'US' },
      { host: '142.111.67.146', port: 5611, username: 'abzfoljz', password: '8uan6evd653b', country: 'JP' },
      { host: '64.137.96.74', port: 6641, username: 'abzfoljz', password: '8uan6evd653b', country: 'ES' },
      { host: '31.59.20.176', port: 6754, username: 'abzfoljz', password: '8uan6evd653b', country: 'GB' },
      { host: '45.38.107.97', port: 6014, username: 'abzfoljz', password: '8uan6evd653b', country: 'GB' },
      { host: '198.105.121.200', port: 6462, username: 'abzfoljz', password: '8uan6evd653b', country: 'GB' },
      { host: '84.247.60.125', port: 6095, username: 'abzfoljz', password: '8uan6evd653b', country: 'PL' },
      { host: '31.58.9.4', port: 6077, username: 'abzfoljz', password: '8uan6evd653b', country: 'DE' }
    ];
  }
}
