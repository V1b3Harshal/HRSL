import { MediaDetails, MediaSearchResult, StreamResult } from '../types';
import type { D1KVAdapter } from '../db/d1kv';

/**
 * Piratexplay Service (Anime & Cartoon Specialist)
 *
 * Scrapes piratexplay.cc catalog, parses embed players, and resolves
 * multi-server streaming links (Turbovid, Abyss, ByseSX, Strmup, etc.)
 */
export class PiratexplayService {
  private baseUrl = 'https://piratexplay.cc';

  constructor(
    private d1kv?: D1KVAdapter,
    private kv?: KVNamespace
  ) {}

  /**
   * Search anime, cartoons, and movies.
   */
  async search(query: string, page: number = 1): Promise<MediaSearchResult[]> {
    const url = `${this.baseUrl}/?s=${encodeURIComponent(query)}&page=${page}`;
    const res = await fetch(url, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'
      },
      signal: AbortSignal.timeout(10000)
    });

    if (!res.ok) {
      throw new Error(`Piratexplay search failed with status ${res.status}`);
    }

    const html = await res.text();
    const results: MediaSearchResult[] = [];

    // Parse items via regex for fast lightweight worker execution
    const articleRegex = /<article[^>]*>([\s\S]*?)<\/article>/gi;
    let match: RegExpExecArray | null;

    while ((match = articleRegex.exec(html)) !== null) {
      const articleHtml = match[1];
      const linkMatch = /<a\s+(?:[^>]*?\s+)?href="([^"]+)"[^>]*>/i.exec(articleHtml);
      const titleMatch = /(?:class="(?:entry-title|title)"[^>]*>|<h2>)([\s\S]*?)<\/(?:a|h2)>/i.exec(articleHtml);
      const imgMatch = /<img\s+(?:[^>]*?\s+)?src="([^"]+)"/i.exec(articleHtml);

      if (linkMatch && linkMatch[1]) {
        const itemUrl = linkMatch[1];
        let title = titleMatch ? titleMatch[1].replace(/<[^>]+>/g, '').trim() : 'Unknown';
        const poster = imgMatch ? imgMatch[1] : undefined;
        const isSeries = itemUrl.includes('/series/');

        results.push({
          id: itemUrl,
          title,
          type: isSeries ? 'tv' : 'movie',
          poster,
          provider: 'piratexplay'
        });
      }
    }

    return results;
  }

  /**
   * Get post details & episodes if series.
   */
  async getDetails(urlOrPath: string): Promise<MediaDetails> {
    const targetUrl = urlOrPath.startsWith('http') ? urlOrPath : `${this.baseUrl}${urlOrPath}`;
    const res = await fetch(targetUrl, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'
      },
      signal: AbortSignal.timeout(10000)
    });

    if (!res.ok) {
      throw new Error(`Piratexplay details failed: ${res.status}`);
    }

    const html = await res.text();
    const isSeries = targetUrl.includes('/series/');

    // Extract title & image
    const titleMatch = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(html);
    const title = titleMatch ? titleMatch[1].replace(/<[^>]+>/g, '').trim() : 'Untitled';

    const descMatch = /<div class="(?:entry-content|desc|description)"[^>]*>([\s\S]*?)<\/div>/i.exec(html);
    const description = descMatch ? descMatch[1].replace(/<[^>]+>/g, '').trim() : undefined;

    const episodes: Array<{ id: string; title: string; season: number; episode: number; data: string }> = [];

    if (isSeries) {
      // Extract episode links
      const epRegex = /<a\s+(?:[^>]*?\s+)?href="([^"]+)"[^>]*class="[^"]*ep-link[^"]*"[^>]*>([\s\S]*?)<\/a>/gi;
      let epMatch: RegExpExecArray | null;
      let epNum = 1;

      while ((epMatch = epRegex.exec(html)) !== null) {
        episodes.push({
          id: epMatch[1],
          title: epMatch[2].replace(/<[^>]+>/g, '').trim(),
          season: 1,
          episode: epNum++,
          data: epMatch[1]
        });
      }
    }

    return {
      id: targetUrl,
      title,
      description,
      type: isSeries ? 'tv' : 'movie',
      provider: 'piratexplay',
      episodes: episodes.length > 0 ? episodes : undefined
    };
  }

  /**
   * Resolve streams for a movie page or episode page.
   */
  async resolveStreams(pageUrl: string): Promise<StreamResult[]> {
    const targetUrl = pageUrl.startsWith('http') ? pageUrl : `${this.baseUrl}${pageUrl}`;
    const res = await fetch(targetUrl, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'
      },
      signal: AbortSignal.timeout(10000)
    });

    if (!res.ok) return [];

    const html = await res.text();
    const results: StreamResult[] = [];

    // Find player iframe
    const iframeMatch = /<iframe[^>]+src="([^"]+)"/i.exec(html);
    if (!iframeMatch || !iframeMatch[1]) return [];

    let playerUrl = iframeMatch[1];
    if (playerUrl.startsWith('//')) playerUrl = 'https:' + playerUrl;
    else if (playerUrl.startsWith('/')) playerUrl = `${this.baseUrl}${playerUrl}`;

    // Fetch player embed
    const pRes = await fetch(playerUrl, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
        'Referer': targetUrl
      },
      signal: AbortSignal.timeout(10000)
    });

    if (!pRes.ok) return [];

    const pHtml = await pRes.text();

    // Extract stream host links (abyssplayer, turbovidhls, bysezejataos, strmup, iqsmartgames)
    const hostRegex = /https?:\/\/(?:[a-zA-Z0-9-]+\.)+(?:com|to|net|org|cc|xyz)\/[a-zA-Z0-9_\-\.\/]+/g;
    const matches = pHtml.match(hostRegex) || [];

    const seen = new Set<string>();
    for (const u of matches) {
      if (
        u.includes('byse') ||
        u.includes('strmup') ||
        u.includes('turbovid') ||
        u.includes('abyss') ||
        u.includes('iqsmart')
      ) {
        if (!seen.has(u)) {
          seen.add(u);
          results.push({
            url: u,
            quality: 1080,
            isM3u8: u.includes('.m3u8') || u.includes('hls'),
            headers: {
              'Referer': playerUrl,
              'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'
            }
          });
        }
      }
    }

    return results;
  }
}
