import { MediaDetails, MediaSearchResult, StreamResult } from '../types';
import type { D1KVAdapter } from '../db/d1kv';

/**
 * NetMirror / CNCVerse Service (Cloudflare Worker backend).
 *
 * Communicates with the upstream stateful NetMirror engine running on Render
 * (https://hrsl1.onrender.com), which manages the 35s cookie bypass, session
 * keepalive, and IP-rot resistant residential egress via Webshare proxies.
 */
export class CNCVerseService {
  private renderBaseUrl: string;

  constructor(
    renderBaseUrl: string = 'https://hrsl1.onrender.com',
    private d1kv?: D1KVAdapter,
    private kv?: KVNamespace
  ) {
    this.renderBaseUrl = renderBaseUrl.replace(/\/+$/, '');
  }

  /**
   * Search titles across CNCVerse / NetMirror catalog.
   */
  async search(query: string, ott: string = 'nf'): Promise<MediaSearchResult[]> {
    const url = `${this.renderBaseUrl}/api/search?q=${encodeURIComponent(query)}&ott=${encodeURIComponent(ott)}`;
    const res = await fetch(url, {
      headers: { 'Accept': 'application/json' },
      signal: AbortSignal.timeout(15000)
    });

    if (!res.ok) {
      throw new Error(`CNCVerse search failed with status ${res.status}`);
    }

    const json = (await res.json()) as { results?: Array<{ id: string; t: string }> };
    const items = json.results || [];

    return items.map(item => ({
      id: item.id,
      title: item.t,
      type: 'movie' as const,
      provider: 'cncverse_mobile' as const
    }));
  }

  /**
   * Get post details & episode list.
   */
  async getDetails(id: string, ott: string = 'nf'): Promise<MediaDetails> {
    const url = `${this.renderBaseUrl}/api/post?id=${encodeURIComponent(id)}&ott=${encodeURIComponent(ott)}`;
    const res = await fetch(url, {
      headers: { 'Accept': 'application/json' },
      signal: AbortSignal.timeout(15000)
    });

    if (!res.ok) {
      throw new Error(`CNCVerse details failed with status ${res.status}`);
    }

    const resJson = (await res.json()) as {
      data?: {
        title?: string;
        year?: string;
        desc?: string;
        image?: string;
        episodes?: Array<{ id: string; ep?: string; t?: string; title?: string }>;
      };
      title?: string;
      year?: string;
      desc?: string;
      image?: string;
      episodes?: Array<{ id: string; ep?: string; t?: string; title?: string }>;
    };
    const data = resJson.data || resJson;
    const episodesList = data.episodes || [];
    const hasEpisodes = Boolean(episodesList.length > 0);

    return {
      id,
      title: data.title || 'Untitled',
      description: data.desc,
      year: data.year ? parseInt(data.year, 10) : undefined,
      poster: data.image,
      type: hasEpisodes ? 'tv' : 'movie',
      provider: 'cncverse_mobile',
      episodes: episodesList.map((ep, idx) => {
        const epNum = parseInt(ep.ep?.replace(/\D/g, '') || '', 10) || (idx + 1);
        return {
          id: ep.id,
          title: ep.title || ep.t || `Episode ${epNum}`,
          season: 1,
          episode: epNum,
          data: ep.id
        };
      })
    };
  }

  /**
   * Resolve streams for movie or episode.
   */
  async resolveStreams(
    id: string,
    title: string = 'Movie',
    season: number = 0,
    episode: number = 0,
    ott: string = 'nf'
  ): Promise<StreamResult[]> {
    const targetUrl = `${this.renderBaseUrl}/api/streams?id=${encodeURIComponent(id)}&title=${encodeURIComponent(title)}&ott=${encodeURIComponent(ott)}`;
    const res = await fetch(targetUrl, {
      headers: { 'Accept': 'application/json' },
      signal: AbortSignal.timeout(25000)
    });

    if (!res.ok) {
      throw new Error(`CNCVerse resolveStreams failed with status ${res.status}`);
    }

    const resJson = (await res.json()) as {
      data?: {
        sources?: Array<{
          file: string;
          label: string;
          type: string;
          proxied_url?: string;
        }>;
        tracks?: Array<{
          file: string;
          label: string;
          kind: string;
        }>;
      };
      sources?: Array<{
        file: string;
        label: string;
        type: string;
        proxied_url?: string;
      }>;
      tracks?: Array<{
        file: string;
        label: string;
        kind: string;
      }>;
    };

    const data = resJson.data || resJson;
    const results: StreamResult[] = [];
    const subtitles = (data.tracks || [])
      .filter(t => t.kind === 'captions' || t.kind === 'subtitles')
      .map(t => ({
        url: t.file,
        name: t.label || 'Subtitle',
        lang: t.label || 'en'
      }));
    for (const s of data.sources || []) {
      const streamUrl = s.proxied_url || (s as { url?: string }).url || s.file;
      if (!streamUrl) continue;
      let quality = 1080;
      if (s.label.includes('720')) quality = 720;
      else if (s.label.includes('480')) quality = 480;
      else if (s.label.includes('4K') || s.label.includes('2160')) quality = 2160;

      results.push({
        url: streamUrl,
        quality,
        isM3u8: (s.type || '').includes('mpegurl') || streamUrl.includes('.m3u8'),
        headers: {
          'Referer': 'https://net52.cc/',
          'User-Agent': 'Mozilla/5.0 (Linux; Android 13; Pixel 5 Build/TQ3A.230901.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/149.0.7827.91 Safari/537.36 /OS.Gatuv3.0'
        },
        subtitles
      });
    }

    return results;
  }
}
