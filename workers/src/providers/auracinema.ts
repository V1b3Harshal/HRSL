import { MediaDetails, MediaEpisode, MediaSearchResult, StreamResult } from '../types';
import { ProxyManager, ProxyEntry } from '../proxy/manager';
import { fetchViaProxy } from '../proxy/tunnel';
import type { D1KVAdapter } from '../db/d1kv';

const DEFAULT_SECRET_B64 = '76iRl07s0xSN9jqmEWAt79EBJZulIQIsV64FZr2O';
const API_BASE_CANDIDATES = [
  'https://api3.aoneroom.com',
  'https://apig.inmoviebox.com',
];
const USER_AGENT =
  'com.community.mbox.in/50020042 (Linux; U; Android 16; en_IN; sdk_gphone64_x86_64; Build/BP22.250325.006; Cronet/133.0.6876.3)';

function base64ToBytes(b64: string): Uint8Array {
  const binaryString = atob(b64);
  const bytes = new Uint8Array(binaryString.length);
  for (let i = 0; i < binaryString.length; i++) {
    bytes[i] = binaryString.charCodeAt(i);
  }
  return bytes;
}

async function md5Hex(data: string | Uint8Array): Promise<string> {
  const bytes = typeof data === 'string' ? new TextEncoder().encode(data) : data;
  const hashBuffer = await crypto.subtle.digest('MD5', bytes);
  return Array.from(new Uint8Array(hashBuffer))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

async function hmacMd5Base64(keyBytes: Uint8Array, message: string): Promise<string> {
  const cryptoKey = await crypto.subtle.importKey(
    'raw',
    keyBytes,
    { name: 'HMAC', hash: 'MD5' },
    false,
    ['sign']
  );
  const msgBytes = new TextEncoder().encode(message);
  const sigBuffer = await crypto.subtle.sign('HMAC', cryptoKey, msgBytes);
  const bytes = new Uint8Array(sigBuffer);
  let binary = '';
  for (let i = 0; i < bytes.byteLength; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

interface AuraCinemaApiResponse<T = Record<string, unknown>> {
  code: number;
  message: string;
  data?: T;
}

interface AuraCinemaSearchGroup {
  topicType?: string;
  subjects?: Array<{
    subjectId: string | number;
    subjectType: number;
    title: string;
    description?: string;
    releaseDate?: string;
    duration?: string;
    cover?: { url: string };
  }>;
}

interface AuraCinemaSubjectDetail {
  subjectId: string | number;
  subjectType: number;
  title: string;
  description?: string;
  releaseDate?: string;
  cover?: { url: string };
}

interface AuraCinemaSeasonData {
  seasons?: Array<{
    seasonNumber?: number;
    episodes?: Array<{
      episodeId?: string | number;
      episodeNumber?: number;
      title?: string;
      cover?: { url: string };
    }>;
  }>;
}

interface AuraCinemaPlayStream {
  url?: string;
  quality?: string | number;
  format?: string;
  signCookie?: string;
}

export class AuraCinemaService {
  private secretBytes: Uint8Array;
  private cachedGuestToken: string | null = null;
  private tokenExpiresMs = 0;
  private deviceId: string;
  private activeBase: string;
  private proxyManager = new ProxyManager();

  constructor(
    preferredBase?: string,
    private d1kv?: D1KVAdapter,
    private kv?: KVNamespace
  ) {
    this.secretBytes = base64ToBytes(DEFAULT_SECRET_B64);
    this.deviceId = '8a9f5d6c2e1b4a30';
    this.activeBase = preferredBase || API_BASE_CANDIDATES[0];
  }

  private async generateClientToken(timestamp: number): Promise<string> {
    const tsStr = timestamp.toString();
    const reversed = tsStr.split('').reverse().join('');
    const hash = await md5Hex(reversed);
    return `${tsStr},${hash}`;
  }

  private async generateSignature(
    method: string,
    accept: string,
    contentType: string,
    url: string,
    body: string | null,
    timestamp: number
  ): Promise<string> {
    const parsed = new URL(url);
    const path = parsed.pathname;

    const params: [string, string][] = [];
    parsed.searchParams.forEach((v, k) => params.push([k, v]));
    params.sort((a, b) => a[0].localeCompare(b[0]));

    const queryString = params.map(([k, v]) => `${k}=${v}`).join('&');
    const canonicalUrl = queryString ? `${path}?${queryString}` : path;

    let bodyLen = '';
    let bodyHash = '';
    if (body !== null) {
      const bBytes = new TextEncoder().encode(body);
      bodyLen = bBytes.length.toString();
      const trimmed = bBytes.slice(0, 102400);
      bodyHash = await md5Hex(trimmed);
    }

    const canonical = [
      method.toUpperCase(),
      accept || '',
      contentType || '',
      bodyLen,
      timestamp.toString(),
      bodyHash,
      canonicalUrl,
    ].join('\n');

    const sigB64 = await hmacMd5Base64(this.secretBytes, canonical);
    return `${timestamp}|2|${sigB64}`;
  }

  private getClientInfo(): string {
    return JSON.stringify({
      package_name: 'com.community.mbox.in',
      version_name: '3.0.03.0529.03',
      version_code: 50020042,
      os: 'android',
      os_version: '16',
      device_id: this.deviceId,
      install_store: 'ps',
      gaid: 'd7578036d13336cc',
      brand: 'google',
      model: 'SM-S918B',
      system_language: 'en',
      net: 'NETWORK_WIFI',
    });
  }

  private async executeWithProxyFallback(
    method: 'GET' | 'POST',
    url: string,
    headers: Record<string, string>,
    body: string | null
  ): Promise<{ status: number; headers: Record<string, string>; text: string }> {
    // 1. Check if cron has pre-verified live proxies in D1 or KV
    let candidates: ProxyEntry[] = [];
    if (this.d1kv) {
      try {
        const cached = await this.d1kv.get<ProxyEntry[]>('LIVE_PROXIES', 'json');
        if (Array.isArray(cached) && cached.length > 0) {
          candidates = cached;
        }
      } catch {}
    } else if (this.kv) {
      try {
        const cached = await this.kv.get('LIVE_PROXIES', 'json');
        if (Array.isArray(cached) && cached.length > 0) {
          candidates = cached as ProxyEntry[];
        }
      } catch {}
    }

    // 2. Fall back to proxyManager pool
    if (candidates.length === 0) {
      const proxies = await this.proxyManager.getProxies(this.d1kv, this.kv);
      candidates = proxies.slice(0, 2);
    }

    // Try the candidates with a 1.5s timeout each
    for (const proxy of candidates.slice(0, 2)) {
      try {
        const resp = await fetchViaProxy(proxy, {
          method,
          url,
          headers,
          body,
          timeoutMs: 1500,
        });

        if (resp.status === 200) {
          return { status: resp.status, headers: resp.headers, text: resp.body };
        }
      } catch (e) {
        console.warn(`Proxy ${proxy.host}:${proxy.port} failed:`, e);
      }
    }
    // Direct fetch fallback if all proxies fail
    const directResp = await fetch(url, {
      method,
      headers,
      body: body || undefined,
    });
    return {
      status: directResp.status,
      headers: Object.fromEntries(directResp.headers.entries()),
      text: await directResp.text(),
    };
  }

  private async getGuestToken(): Promise<string> {
    const now = Date.now();
    if (this.cachedGuestToken && now < this.tokenExpiresMs) {
      return this.cachedGuestToken;
    }

    for (const base of API_BASE_CANDIDATES) {
      try {
        const url = `${base}/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=4516404531735022304&page=1&perPage=1`;
        const clientToken = await this.generateClientToken(now);
        const signature = await this.generateSignature('GET', 'application/json', 'application/json', url, null, now);

        const resp = await this.executeWithProxyFallback(
          'GET',
          url,
          {
            'user-agent': USER_AGENT,
            accept: 'application/json',
            'content-type': 'application/json',
            connection: 'keep-alive',
            'x-client-token': clientToken,
            'x-tr-signature': signature,
            'x-client-info': this.getClientInfo(),
          },
          null
        );

        if (resp.status === 200) {
          const xUser = resp.headers['x-user'];
          if (xUser) {
            const parsed = JSON.parse(xUser) as { token?: string };
            if (parsed.token) {
              this.activeBase = base;
              this.cachedGuestToken = parsed.token;
              this.tokenExpiresMs = now + 3600 * 1000;
              return this.cachedGuestToken;
            }
          }
        }
      } catch {}
    }

    return '';
  }

  private async request<T>(
    method: 'GET' | 'POST',
    path: string,
    body: Record<string, unknown> | null = null,
    queryParams: Record<string, string | number> = {}
  ): Promise<AuraCinemaApiResponse<T>> {
    const now = Date.now();
    const token = await this.getGuestToken();

    for (const base of [this.activeBase, ...API_BASE_CANDIDATES.filter((b) => b !== this.activeBase)]) {
      try {
        const urlObj = new URL(`${base}${path}`);
        for (const [k, v] of Object.entries(queryParams)) {
          urlObj.searchParams.set(k, String(v));
        }
        const fullUrl = urlObj.toString();
        const bodyStr = body ? JSON.stringify(body) : null;
        const contentType = method === 'POST' ? 'application/json; charset=utf-8' : 'application/json';

        const clientToken = await this.generateClientToken(now);
        const signature = await this.generateSignature(method, 'application/json', contentType, fullUrl, bodyStr, now);

        const headers: Record<string, string> = {
          'user-agent': USER_AGENT,
          accept: 'application/json',
          'content-type': contentType,
          connection: 'keep-alive',
          'x-client-token': clientToken,
          'x-tr-signature': signature,
          'x-client-info': this.getClientInfo(),
        };

        if (token) {
          headers['Authorization'] = `Bearer ${token}`;
        }

        const resp = await this.executeWithProxyFallback(method, fullUrl, headers, bodyStr);

        if (resp.status === 200) {
          this.activeBase = base;
          return JSON.parse(resp.text) as AuraCinemaApiResponse<T>;
        }
      } catch {}
    }

    throw new Error('All AuraCinema upstream API bases and proxies failed');
  }

  // --- Public Provider API ---

  async search(query: string, page = 1): Promise<MediaSearchResult[]> {
    const payload = { page, perPage: 20, keyword: query };
    const res = await this.request<{ results?: AuraCinemaSearchGroup[] }>(
      'POST',
      '/wefeed-mobile-bff/subject-api/search/v2',
      payload
    );

    const list: MediaSearchResult[] = [];
    const results = res?.data?.results || [];
    for (const group of results) {
      for (const item of group.subjects || []) {
        list.push({
          id: String(item.subjectId),
          title: item.title,
          provider: 'auracinema',
          type: item.subjectType === 1 ? 'movie' : 'tv',
          poster: item.cover?.url,
          year: item.releaseDate ? parseInt(item.releaseDate.slice(0, 4), 10) : undefined,
        });
      }
    }
    return list;
  }

  async getDetails(subjectId: string): Promise<MediaDetails> {
    const res = await this.request<{ subject?: AuraCinemaSubjectDetail }>(
      'GET',
      '/wefeed-mobile-bff/subject-api/get',
      null,
      { subjectId }
    );
    const d = res?.data?.subject;
    if (!d) throw new Error('Subject not found');

    const type = d.subjectType === 1 ? 'movie' : 'tv';
    const episodes: MediaEpisode[] = [];

    if (type === 'tv') {
      try {
        const seasonRes = await this.request<AuraCinemaSeasonData>(
          'GET',
          '/wefeed-mobile-bff/subject-api/season-info',
          null,
          { subjectId }
        );
        const seasons = seasonRes?.data?.seasons || [];
        for (const s of seasons) {
          for (const ep of s.episodes || []) {
            episodes.push({
              id: `${subjectId}:${s.seasonNumber || 1}:${ep.episodeNumber || 1}`,
              title: ep.title || `Episode ${ep.episodeNumber}`,
              season: s.seasonNumber || 1,
              episode: ep.episodeNumber || 1,
              data: String(ep.episodeId || subjectId),
              poster: ep.cover?.url || d.cover?.url,
            });
          }
        }
      } catch {}
    }

    return {
      id: String(d.subjectId),
      title: d.title,
      provider: 'auracinema',
      type,
      year: d.releaseDate ? parseInt(d.releaseDate.slice(0, 4), 10) : undefined,
      description: d.description,
      poster: d.cover?.url,
      episodes: episodes.length > 0 ? episodes : undefined,
    };
  }

  async resolveStreams(subjectId: string, season = 0, episode = 0): Promise<StreamResult[]> {
    const queryParams: Record<string, string | number> = { subjectId };

    if (season > 0 || episode > 0) {
      try {
        const seasonRes = await this.request<AuraCinemaSeasonData>(
          'GET',
          '/wefeed-mobile-bff/subject-api/season-info',
          null,
          { subjectId }
        );
        const seasons = seasonRes?.data?.seasons || [];
        const targetSeason = seasons.find((s) => s.seasonNumber === (season || 1)) || seasons[0];
        if (targetSeason && targetSeason.episodes) {
          const targetEp = targetSeason.episodes.find((e) => e.episodeNumber === (episode || 1)) || targetSeason.episodes[0];
          if (targetEp && targetEp.episodeId) {
            queryParams['episodeId'] = String(targetEp.episodeId);
            queryParams['se'] = season || 1;
            queryParams['ep'] = episode || 1;
          }
        }
      } catch {}
    }

    const res = await this.request<{ streams?: AuraCinemaPlayStream[] }>(
      'GET',
      '/wefeed-mobile-bff/subject-api/play-info',
      null,
      queryParams
    );
    const rawStreams = res?.data?.streams || [];

    const results: StreamResult[] = [];
    for (const s of rawStreams) {
      if (s.url) {
        const headers: Record<string, string> = {
          'User-Agent': USER_AGENT,
        };
        if (!s.url.includes('hakunaymatata.com') && !s.url.includes('bcdn')) {
          headers['Referer'] = this.activeBase;
        }
        if (s.signCookie) {
          headers['Cookie'] = s.signCookie;
        }

        results.push({
          url: s.url,
          quality: typeof s.quality === 'number' ? s.quality : parseInt(String(s.quality || '0'), 10) || undefined,
          isM3u8: s.format === 'HLS' || s.url.includes('.m3u8') || s.url.includes('.mpd'),
          headers,
        });
      }
    }
    return results;
  }
}
