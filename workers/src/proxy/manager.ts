const WEBSHARE_API_URL =
  'https://proxy.webshare.io/api/v2/proxy/list/?mode=direct&page=1&page_size=25';
const WEBSHARE_TOKEN = 'pafwr4muopu4i3uqm50hahag9vgyo01ok480b6ze';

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

  async getProxies(d1kv?: D1KVAdapter, kv?: KVNamespace): Promise<ProxyEntry[]> {
    const now = Date.now();

    // 1. In-memory check
    if (this.inMemoryPool.length > 0 && now - this.lastFetchedMs < this.CACHE_TTL_MS) {
      return this.inMemoryPool;
    }

    // 2. D1 / KV Cache check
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

    // 3. Fetch fresh from Webshare API
    try {
      const res = await fetch(WEBSHARE_API_URL, {
        headers: {
          Authorization: `Token ${WEBSHARE_TOKEN}`,
          'User-Agent': 'HRSL-Worker-Edge/1.0',
        },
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

        const pool: ProxyEntry[] = [];
        for (const item of data.results || []) {
          if (item.valid && item.proxy_address && item.port) {
            pool.push({
              host: item.proxy_address,
              port: item.port,
              username: item.username,
              password: item.password,
              country: item.country_code,
            });
          }
        }

        if (pool.length > 0) {
          // Sort to prioritize Asia (JP) and non-GB/EU countries first
          pool.sort((a, b) => {
            if (a.country === 'JP') return -1;
            if (b.country === 'JP') return 1;
            if (a.country === 'US') return -1;
            if (b.country === 'US') return 1;
            return 0;
          });

          this.inMemoryPool = pool;
          this.lastFetchedMs = now;

          if (d1kv) {
            await d1kv.put('webshare_pool', JSON.stringify(pool), {
              expirationTtl: 1800, // 30 minutes in D1
            });
          } else if (kv) {
            await kv.put('webshare_pool', JSON.stringify(pool), {
              expirationTtl: 1800, // 30 minutes in KV
            });
          }

          return this.inMemoryPool;
        }
      }
    } catch (e) {
      console.error('Failed to fetch Webshare proxy list:', e);
    }

    // Fallback static Webshare pool
    return [
      { host: '142.111.67.146', port: 5611, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'JP' },
      { host: '198.23.243.226', port: 6361, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'US' },
      { host: '38.154.185.97', port: 6370, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'US' },
      { host: '191.96.254.138', port: 6185, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'US' },
      { host: '64.137.96.74', port: 6641, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'ES' },
      { host: '31.59.20.176', port: 6754, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'GB' },
      { host: '45.38.107.97', port: 6014, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'GB' },
      { host: '198.105.121.200', port: 6462, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'GB' },
      { host: '84.247.60.125', port: 6095, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'PL' },
      { host: '31.58.9.4', port: 6077, username: 'gqyhirww', password: 'y09errjl3b1e', country: 'DE' }
    ];
  }
}
