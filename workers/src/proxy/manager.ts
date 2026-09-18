const WEBSHARE_API_URL =
  'https://proxy.webshare.io/api/v2/proxy/list/?mode=direct&page=1&page_size=25';
const WEBSHARE_TOKEN = 'zzgx11frw4x8qrbk0wjolzkk4knqni6x4o2fx53r';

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
      {
        host: '142.111.67.146',
        port: 5611,
        username: 'abzfoljz',
        password: '8uan6evd653b',
        country: 'JP',
      },
      {
        host: '198.23.243.226',
        port: 6361,
        username: 'abzfoljz',
        password: '8uan6evd653b',
        country: 'US',
      },
      {
        host: '64.137.96.74',
        port: 6641,
        username: 'abzfoljz',
        password: '8uan6evd653b',
        country: 'ES',
      },
    ];
  }
}
