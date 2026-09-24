import { MediaDetails, MediaSearchResult, StreamResult } from '../types';
import type { D1KVAdapter } from '../db/d1kv';

/**
 * 4K HDHUB / UHD Scraper Service (Edge Worker Implementation)
 *
 * Scrapes 4K / 1080p high-bitrate releases. Dynamically resolves current mirror
 * domains from GitHub catalog (domains.json) with fallback to verified mirrors.
 */
export class FourKHDHubService {
  private primaryMirror = 'https://new6.hdhub4u.cl';
  private domainsCatalogUrl = 'https://raw.githubusercontent.com/phisher98/TVVVV/refs/heads/main/domains.json';

  constructor(
    private d1kv?: D1KVAdapter,
    private kv?: KVNamespace
  ) {}

  /**
   * Resolves the latest active mirror from domains.json.
   */
  private async getActiveBase(): Promise<string> {
    try {
      const res = await fetch(this.domainsCatalogUrl, {
        headers: { 'Accept': 'application/json' },
        signal: AbortSignal.timeout(3000)
      });
      if (res.ok) {
        const data = (await res.json()) as Record<string, string>;
        if (data['HDHUB4u']) return data['HDHUB4u'].replace(/\/+$/, '');
        if (data['4khdhub']) return data['4khdhub'].replace(/\/+$/, '');
      }
    } catch {
      // Use fallback mirror if catalog fetch fails
    }
    return this.primaryMirror;
  }

  /**
   * Search titles for 4K / UHD content.
   */
  async search(query: string): Promise<MediaSearchResult[]> {
    const base = await this.getActiveBase();
    const url = `${base}/search/${encodeURIComponent(query)}`;
    const res = await fetch(url, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0.0.0 Safari/537.36'
      },
      signal: AbortSignal.timeout(10000)
    });

    if (!res.ok) {
      throw new Error(`4KHDHub search failed with status ${res.status}`);
    }

    const html = await res.text();
    const results: MediaSearchResult[] = [];

    // Parse items via regex for fast lightweight worker execution
    const itemRegex = /<li[^>]*class="[^"]*recent-movies[^"]*"[^>]*>([\s\S]*?)<\/li>/gi;
    let match: RegExpExecArray | null;

    while ((match = itemRegex.exec(html)) !== null) {
      const block = match[1];
      const linkMatch = /<a\s+(?:[^>]*?\s+)?href="([^"]+)"[^>]*>/i.exec(block);
      const titleMatch = /(?:<p class="entry-title"[^>]*>|<h2>|<figcaption>)([\s\S]*?)<\/(?:p|h2|figcaption)>/i.exec(block);
      const imgMatch = /<img\s+(?:[^>]*?\s+)?src="([^"]+)"/i.exec(block);

      if (linkMatch && linkMatch[1]) {
        const itemUrl = linkMatch[1];
        let title = titleMatch ? titleMatch[1].replace(/<[^>]+>/g, '').trim() : 'Unknown UHD';
        const poster = imgMatch ? imgMatch[1] : undefined;

        results.push({
          id: itemUrl,
          title,
          type: itemUrl.includes('-series') || itemUrl.includes('/series') ? 'tv' : 'movie',
          poster,
          provider: '4khdhub'
        });
      }
    }

    return results;
  }

  /**
   * Get post details & download / stream links.
   */
  async getDetails(itemUrl: string): Promise<MediaDetails> {
    const res = await fetch(itemUrl, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0.0.0 Safari/537.36'
      },
      signal: AbortSignal.timeout(10000)
    });

    if (!res.ok) {
      throw new Error(`4KHDHub details failed: ${res.status}`);
    }

    const html = await res.text();

    const titleMatch = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(html);
    const title = titleMatch ? titleMatch[1].replace(/<[^>]+>/g, '').trim() : 'UHD Content';

    const descMatch = /<div class="entry-content"[^>]*>([\s\S]*?)<\/div>/i.exec(html);
    const description = descMatch ? descMatch[1].replace(/<[^>]+>/g, '').trim() : undefined;

    return {
      id: itemUrl,
      title,
      description,
      type: itemUrl.includes('-series') ? 'tv' : 'movie',
      provider: '4khdhub'
    };
  }

  /**
   * Resolve direct streams and file links.
   */
  async resolveStreams(pageUrl: string): Promise<StreamResult[]> {
    const res = await fetch(pageUrl, {
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0.0.0 Safari/537.36'
      },
      signal: AbortSignal.timeout(12000)
    });

    if (!res.ok) return [];

    const html = await res.text();
    const results: StreamResult[] = [];

    // Extract streaming and cloud links (hdstream4u, hubcloud, hubcdn, hubstream, hubdrive, hblinks, pixeldrain)
    const linkRegex = /href="([^"]+(?:hdstream4u\.com|hubcloud\.[a-z]+|hubcdn\.[a-z]+|hubstream\.[a-z]+|hubdrive\.[a-z]+|hblinks\.[a-z]+|pixeldrain\.com)\/[^"]+)"/gi;
    let lMatch: RegExpExecArray | null;

    const discoveredUrls: string[] = [];
    while ((lMatch = linkRegex.exec(html)) !== null) {
      discoveredUrls.push(lMatch[1]);
    }

    const seen = new Set<string>();
    for (const link of discoveredUrls) {
      if (seen.has(link)) continue;
      seen.add(link);

      let quality = 1080;
      if (link.includes('4K') || link.includes('2160p')) quality = 2160;
      else if (link.includes('720p')) quality = 720;

      results.push({
        url: link,
        quality,
        isM3u8: link.includes('.m3u8') || link.includes('hls'),
        headers: {
          'Referer': pageUrl,
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0.0.0 Safari/537.36'
        }
      });
    }

    return results;
  }
}
