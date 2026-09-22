import { StreamResult } from '../types';

/**
 * In-memory L1 cache inside the Cloudflare Worker isolate.
 * Avoids repeated D1 queries for hot titles on the same edge PoP (0 reads, 0ms latency).
 */
const isolateStreamMemoryCache = new Map<string, { data: StreamResult[]; exp: number }>();
const isolateKvMemoryCache = new Map<string, { value: string; exp: number }>();

export class D1KVAdapter {
  constructor(private db: D1Database) {}

  async get<T = unknown>(key: string, type: 'json' | 'text' = 'json'): Promise<T | null> {
    const now = Math.floor(Date.now() / 1000);

    // 1. L1 Isolate Memory Cache check
    const mem = isolateKvMemoryCache.get(key);
    if (mem && mem.exp > now) {
      if (type === 'text') return mem.value as unknown as T;
      try {
        return JSON.parse(mem.value) as T;
      } catch {
        return null;
      }
    }

    // 2. L2 D1 Database check
    try {
      const row = await this.db
        .prepare(
          'SELECT value, expires_at FROM kv_store WHERE key = ? AND (expires_at IS NULL OR expires_at > unixepoch())'
        )
        .bind(key)
        .first<{ value: string; expires_at: number | null }>();

      if (!row || !row.value) {
        return null;
      }

      // Store in L1 isolate cache
      const exp = row.expires_at ?? now + 300;
      isolateKvMemoryCache.set(key, { value: row.value, exp });

      if (type === 'text') return row.value as unknown as T;
      return JSON.parse(row.value) as T;
    } catch (err) {
      console.error(`[D1KV] Error fetching key "${key}":`, err);
      return null;
    }
  }

  async put(key: string, value: string, options?: { expirationTtl?: number }): Promise<void> {
    const now = Math.floor(Date.now() / 1000);
    const ttl = options?.expirationTtl;
    const expiresAt = ttl ? now + ttl : null;

    // Update L1 isolate memory
    isolateKvMemoryCache.set(key, { value, exp: expiresAt ?? now + 86400 });

    // Write to L2 D1 Database
    try {
      await this.db
        .prepare(
          `INSERT INTO kv_store (key, value, expires_at)
           VALUES (?, ?, ?)
           ON CONFLICT(key) DO UPDATE SET value = excluded.value, expires_at = excluded.expires_at`
        )
        .bind(key, value, expiresAt)
        .run();
    } catch (err) {
      console.error(`[D1KV] Error putting key "${key}":`, err);
    }
  }

  async delete(key: string): Promise<void> {
    isolateKvMemoryCache.delete(key);
    try {
      await this.db.prepare('DELETE FROM kv_store WHERE key = ?').bind(key).run();
    } catch (err) {
      console.error(`[D1KV] Error deleting key "${key}":`, err);
    }
  }
}

export class D1StreamStore {
  constructor(private db: D1Database) {}

  async getStream(cacheKey: string): Promise<StreamResult[] | null> {
    const now = Math.floor(Date.now() / 1000);

    // 1. L1 Memory Cache
    const mem = isolateStreamMemoryCache.get(cacheKey);
    if (mem && mem.exp > now) {
      return mem.data;
    }

    // 2. L2 D1 Cache
    try {
      const row = await this.db
        .prepare(
          'SELECT payload, expires_at FROM stream_cache WHERE cache_key = ? AND expires_at > unixepoch()'
        )
        .bind(cacheKey)
        .first<{ payload: string; expires_at: number }>();

      if (!row || !row.payload) {
        return null;
      }

      const parsed = JSON.parse(row.payload) as StreamResult[];
      isolateStreamMemoryCache.set(cacheKey, { data: parsed, exp: row.expires_at });
      return parsed;
    } catch (err) {
      console.error(`[D1StreamStore] Error getting stream for key "${cacheKey}":`, err);
      return null;
    }
  }

  async putStream(
    cacheKey: string,
    provider: string,
    mediaId: string,
    season: number,
    episode: number,
    streams: StreamResult[],
    ttlSeconds: number
  ): Promise<void> {
    const now = Math.floor(Date.now() / 1000);
    const expiresAt = now + Math.max(ttlSeconds, 60);

    // Update L1
    isolateStreamMemoryCache.set(cacheKey, { data: streams, exp: expiresAt });

    // Write to D1
    try {
      const payloadStr = JSON.stringify(streams);
      await this.db
        .prepare(
          `INSERT INTO stream_cache (cache_key, provider, media_id, season, episode, payload, expires_at)
           VALUES (?, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(cache_key) DO UPDATE SET
             payload = excluded.payload,
             expires_at = excluded.expires_at`
        )
        .bind(cacheKey, provider, mediaId, season, episode, payloadStr, expiresAt)
        .run();
    } catch (err) {
      console.error(`[D1StreamStore] Error putting stream for key "${cacheKey}":`, err);
    }
  }

  static async purgeExpired(db: D1Database): Promise<{ streamsPurged: number; kvPurged: number }> {
    try {
      const streamRes = await db
        .prepare('DELETE FROM stream_cache WHERE expires_at < unixepoch()')
        .run();
      const kvRes = await db
        .prepare('DELETE FROM kv_store WHERE expires_at IS NOT NULL AND expires_at < unixepoch()')
        .run();
      const sessionRes = await db
        .prepare("DELETE FROM device_sessions WHERE expires_at < unixepoch() * 1000 OR status = 'revoked'")
        .run();

      const streamsPurged = streamRes.meta?.changes || 0;
      const kvPurged = kvRes.meta?.changes || 0;
      const sessionsPurged = sessionRes.meta?.changes || 0;

      console.log(
        `[D1 Purge] Expired items cleaned: ${streamsPurged} streams, ${kvPurged} kv entries, ${sessionsPurged} sessions`
      );
      return { streamsPurged, kvPurged };
    } catch (err) {
      console.error('[D1 Purge] Failed to purge expired entries:', err);
      return { streamsPurged: 0, kvPurged: 0 };
    }
  }
}
