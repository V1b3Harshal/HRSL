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
 * Collapse any client-supplied provider label into its canonical wire id.
 * App call sites hand over display names ("Aura Cinema"), so cache keys and
 * provider gates must derive from one normalized form — otherwise a client's
 * seed writes a key its own resolve can never read back.
 */
export function normalizeProviderId(provider?: string | null): ProviderId {
  const slug = String(provider ?? '')
    .toLowerCase()
    .replace(/\s+/g, '');
  // Unknown labels normalize best-effort and are rejected by each route's
  // provider gate; the cast only carries the label into those comparisons.
  return (slug || 'auracinema') as ProviderId;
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
