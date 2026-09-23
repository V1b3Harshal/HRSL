export interface Bindings {
  DB: D1Database;
  STREAM_CACHE?: KVNamespace;
  ENVIRONMENT: string;
  API_VERSION: string;
  API_SECRET?: string;
  ADMIN_SECRET?: string;
  JWT_SECRET?: string;
  CLERK_SECRET_KEY?: string;
  CLERK_PUBLISHABLE_KEY: string;
  TURNSTILE_SECRET_KEY?: string;
  TURNSTILE_SITE_KEY?: string;
}

export type ProviderId =
  | 'auracinema'
  | 'cncverse'
  | 'cncverse_mobile'
  | 'piratexplay'
  | '4khdhub'
  | 'kitsuneanime'
  | 'onyx4k';

/**
 * Resolve OTT service code from provider alias or explicit parameter.
 * NetMirror OTT mirror codes:
 * nf = Netflix (Velvet)
 * pv = Prime Video (Cobalt)
 * hs = Hotstar (Solaris) / Marvel (Apex) / Star Wars (Cosmos)
 * dp = Disney+ (Fable) / Pixar (Tooncraft)
 */
export function resolveOttCode(provider?: string | null, requestedOtt?: string | null): string {
  if (requestedOtt && requestedOtt.trim()) {
    return requestedOtt.trim().toLowerCase();
  }
  const p = String(provider ?? '').toLowerCase();
  if (p.includes('prime') || p.includes('cobalt') || p === 'pv') return 'pv';
  if (
    p.includes('hotstar') || p.includes('solaris') ||
    p.includes('marvel') || p.includes('apex') ||
    p.includes('starwars') || p.includes('cosmos') || p === 'hs'
  ) return 'hs';
  if (
    p.includes('disney') || p.includes('fable') ||
    p.includes('pixar') || p.includes('tooncraft') || p === 'dp'
  ) return 'dp';
  return 'nf';
}

/**
 * Collapse any client-supplied provider label to canonical wire id.
 * Maps all OTT aliases (velvet, cobalt, solaris, netflix, prime, etc.) to cncverse_mobile.
 */
export function normalizeProviderId(provider?: string | null): ProviderId {
  const slug = String(provider ?? '')
    .toLowerCase()
    .replace(/[^a-z0-9_]/g, '');

  if (
    slug.includes('netflix') || slug.includes('velvet') ||
    slug.includes('prime') || slug.includes('cobalt') ||
    slug.includes('hotstar') || slug.includes('solaris') ||
    slug.includes('disney') || slug.includes('fable') ||
    slug.includes('marvel') || slug.includes('apex') ||
    slug.includes('starwars') || slug.includes('cosmos') ||
    slug.includes('pixar') || slug.includes('tooncraft') ||
    slug.includes('cncverse') || slug.includes('netmirror') || slug.includes('net52')
  ) {
    return 'cncverse_mobile';
  }
  if (slug.includes('piratexplay') || slug.includes('kitsune')) {
    return 'piratexplay';
  }
  if (
    slug.includes('4khdhub') || slug.includes('fourkhdhub') ||
    slug.includes('onyx') || slug.includes('uhd') || slug.includes('hdhub4u')
  ) {
    return '4khdhub';
  }
  return 'auracinema';
}

export interface StreamHeader {
  [key: string]: string;
}

export interface StreamSubtitle {
  url: string;
  name: string;
  lang: string;
}

export interface StreamResult {
  url: string;
  quality?: number;
  isM3u8: boolean;
  headers?: StreamHeader;
  subtitles?: StreamSubtitle[];
}

export interface MediaEpisode {
  id: string;
  title: string;
  season?: number;
  episode?: number;
  data: string;
  poster?: string;
}

export interface MediaDetails {
  id: string;
  title: string;
  provider: ProviderId;
  type: 'movie' | 'tv';
  year?: number;
  description?: string;
  poster?: string;
  episodes?: MediaEpisode[];
}

export interface MediaSearchResult {
  id: string;
  title: string;
  provider: ProviderId;
  type: 'movie' | 'tv';
  poster?: string;
  year?: number;
}

// --- Single-Flight Pipeline Protocol ---

export interface PipelineStep {
  id: string;
  method: 'GET' | 'POST';
  url: string;
  headers: Record<string, string>;
  body?: string;
  isCaptchaCandidate?: boolean;
}

export interface PipelineExtraction {
  stepId: string;
  type: 'JSON_PATH' | 'REGEX';
  target: string; // e.g. "data.streams[0].url" or "video_link"
  outputType: 'STREAM_URL' | 'AUTH_HEADER' | 'NEXT_URL';
  headerKey?: string;
}

export interface PipelineRecipe {
  provider: ProviderId;
  id: string;
  steps: PipelineStep[];
  extractions: PipelineExtraction[];
  playbackHeaders: Record<string, string>;
}
