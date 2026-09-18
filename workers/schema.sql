-- Stream Cache Table for resolved and seeded video streams
CREATE TABLE IF NOT EXISTS stream_cache (
    cache_key TEXT PRIMARY KEY,
    provider TEXT NOT NULL,
    media_id TEXT NOT NULL,
    season INTEGER DEFAULT 0,
    episode INTEGER DEFAULT 0,
    payload TEXT NOT NULL,
    expires_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_stream_cache_exp ON stream_cache(expires_at);

-- General KV store for proxies, imdb verifications, and client-reported blocklists
CREATE TABLE IF NOT EXISTS kv_store (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    expires_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_kv_store_exp ON kv_store(expires_at);
