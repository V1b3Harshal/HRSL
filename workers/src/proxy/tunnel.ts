import { connect } from 'cloudflare:sockets';
import { ProxyEntry } from './manager';

export interface TunneledRequestOptions {
  method: 'GET' | 'POST';
  url: string;
  headers: Record<string, string>;
  body?: string | null;
  timeoutMs?: number;
}

export interface TunneledResponse {
  status: number;
  headers: Record<string, string>;
  body: string;
}

/**
 * Fast CONNECT method probe: verifies if the proxy allows HTTPS CONNECT tunneling
 * to targetHost:targetPort within timeoutMs (default 1200ms).
 */
export async function probeConnect(
  proxy: ProxyEntry,
  targetHost: string,
  targetPort = 443,
  timeoutMs = 1200
): Promise<boolean> {
  try {
    const socket = connect({
      hostname: proxy.host,
      port: proxy.port,
    });

    const reader = socket.readable.getReader();
    const writer = socket.writable.getWriter();
    const encoder = new TextEncoder();
    const decoder = new TextDecoder();

    const timeoutPromise = new Promise<boolean>((resolve) =>
      setTimeout(() => resolve(false), timeoutMs)
    );

    const probe = async (): Promise<boolean> => {
      try {
        let authHeader = '';
        if (proxy.username && proxy.password) {
          authHeader = `Proxy-Authorization: Basic ${btoa(`${proxy.username}:${proxy.password}`)}\r\n`;
        }
        const payload = `CONNECT ${targetHost}:${targetPort} HTTP/1.1\r\nHost: ${targetHost}:${targetPort}\r\n${authHeader}\r\n`;
        await writer.write(encoder.encode(payload));

        let buf = '';
        while (!buf.includes('\r\n\r\n')) {
          const { value, done } = await reader.read();
          if (done) return false;
          buf += decoder.decode(value, { stream: true });
        }
        return /^HTTP\/[0-9.]+\s+200/i.test(buf);
      } catch {
        return false;
      } finally {
        try {
          socket.close();
        } catch {}
      }
    };

    return await Promise.race([probe(), timeoutPromise]);
  } catch {
    return false;
  }
}

/**
 * Executes an HTTPS request through an HTTP forward proxy using cloudflare:sockets.
 * 1. Opens TCP connection to proxy (host:port).
 * 2. Establishes HTTP CONNECT tunnel to targetHost:443.
 * 3. Upgrades the socket to TLS via socket.startTls().
 * 4. Dispatches the HTTPS request through the encrypted tunnel and reads the response.
 */
export async function fetchViaProxy(
  proxy: ProxyEntry,
  options: TunneledRequestOptions
): Promise<TunneledResponse> {
  const targetUrl = new URL(options.url);
  const targetHost = targetUrl.hostname;
  const targetPort = targetUrl.port ? parseInt(targetUrl.port, 10) : 443;
  const targetPath = (targetUrl.pathname || '/') + (targetUrl.search || '');

  // 1. Open raw TCP socket to the proxy with starttls capability
  const socket = connect(
    { hostname: proxy.host, port: proxy.port },
    { secureTransport: 'starttls', allowHalfOpen: false }
  );
  const reader = socket.readable.getReader();
  const writer = socket.writable.getWriter();
  const encoder = new TextEncoder();
  const decoder = new TextDecoder();

  const timeoutPromise = new Promise<never>((_, reject) =>
    setTimeout(() => reject(new Error(`Proxy ${proxy.host}:${proxy.port} timed out`)), options.timeoutMs || 4000)
  );

  async function execute(): Promise<TunneledResponse> {
    try {
      // 2. Send HTTP CONNECT tunnel request
      let authHeader = '';
      if (proxy.username && proxy.password) {
        authHeader = `Proxy-Authorization: Basic ${btoa(`${proxy.username}:${proxy.password}`)}\r\n`;
      }
      const connectPayload = `CONNECT ${targetHost}:${targetPort} HTTP/1.1\r\nHost: ${targetHost}:${targetPort}\r\nProxy-Connection: Keep-Alive\r\n${authHeader}User-Agent: Mozilla/5.0\r\n\r\n`;
      await writer.write(encoder.encode(connectPayload));

      // 3. Read until CONNECT response headers finish (\r\n\r\n)
      let connectBuf = '';
      while (!connectBuf.includes('\r\n\r\n')) {
        const { value, done } = await reader.read();
        if (done) throw new Error('Proxy closed connection during CONNECT handshake');
        connectBuf += decoder.decode(value, { stream: true });
      }

      const statusMatch = connectBuf.match(/^HTTP\/[0-9.]+\s+(\d+)/i);
      const statusCode = statusMatch ? parseInt(statusMatch[1], 10) : 0;
      if (statusCode !== 200) {
        throw new Error(`Proxy CONNECT failed with HTTP ${statusCode}`);
      }

      // 4. Release raw streams before upgrading to TLS
      reader.releaseLock();
      writer.releaseLock();

      // 5. Upgrade the socket to TLS
      const tlsSocket = socket.startTls({
        expectedServerHostname: targetHost,
      });

      const tlsReader = tlsSocket.readable.getReader();
      const tlsWriter = tlsSocket.writable.getWriter();

      // 6. Build the HTTPS request payload
      const requestHeaders: Record<string, string> = {
        Host: targetHost,
        Connection: 'close',
        'Accept-Encoding': 'identity',
        ...options.headers,
      };

      let bodyBytes: Uint8Array | null = null;
      if (options.body) {
        bodyBytes = encoder.encode(options.body);
        requestHeaders['Content-Length'] = bodyBytes.length.toString();
      }

      const headerLines = Object.entries(requestHeaders).map(([k, v]) => `${k}: ${v}`);
      const httpPayload = `${options.method} ${targetPath} HTTP/1.1\r\n${headerLines.join('\r\n')}\r\n\r\n`;

      await tlsWriter.write(encoder.encode(httpPayload));
      if (bodyBytes) {
        await tlsWriter.write(bodyBytes);
      }

      // 7. Read response headers and body incrementally
      let responseText = '';
      let parsedHeaders: Record<string, string> = {};
      let headerEndIdx = -1;
      let expectedContentLength: number | null = null;
      let isChunked = false;

      while (true) {
        const { value, done } = await tlsReader.read();
        if (done) break;
        responseText += decoder.decode(value, { stream: true });

        // Check if headers finished
        if (headerEndIdx === -1) {
          headerEndIdx = responseText.indexOf('\r\n\r\n');
          if (headerEndIdx !== -1) {
            const rawHeaders = responseText.slice(0, headerEndIdx);
            const lines = rawHeaders.split('\r\n').slice(1);
            for (const line of lines) {
              const colonIdx = line.indexOf(':');
              if (colonIdx !== -1) {
                const key = line.slice(0, colonIdx).trim().toLowerCase();
                const val = line.slice(colonIdx + 1).trim();
                parsedHeaders[key] = val;
              }
            }

            if (parsedHeaders['content-length']) {
              expectedContentLength = parseInt(parsedHeaders['content-length'], 10);
            }
            if (parsedHeaders['transfer-encoding']?.toLowerCase().includes('chunked')) {
              isChunked = true;
            }
          }
        }

        // Check if body is fully received
        if (headerEndIdx !== -1) {
          const bodyLength = new TextEncoder().encode(responseText.slice(headerEndIdx + 4)).length;
          if (expectedContentLength !== null && bodyLength >= expectedContentLength) {
            break;
          }
          if (isChunked && (responseText.endsWith('0\r\n\r\n') || responseText.includes('\r\n0\r\n\r\n'))) {
            break;
          }
        }
      }

      if (headerEndIdx === -1) {
        throw new Error('Malformed HTTP response: no header delimiter');
      }

      const rawHeaders = responseText.slice(0, headerEndIdx);
      const responseBody = responseText.slice(headerEndIdx + 4);
      const respStatusMatch = rawHeaders.match(/^HTTP\/[0-9.]+\s+(\d+)/i);
      const respStatus = respStatusMatch ? parseInt(respStatusMatch[1], 10) : 500;

      let cleanBody = responseBody;
      if (isChunked) {
        cleanBody = decodeChunked(responseBody);
      }

      return {
        status: respStatus,
        headers: parsedHeaders,
        body: cleanBody,
      };
    } finally {
      try {
        socket.close();
      } catch {}
    }
  }

  return Promise.race([execute(), timeoutPromise]);
}
function decodeChunked(chunkedText: string): string {
  let result = '';
  let index = 0;

  while (index < chunkedText.length) {
    const nextNewline = chunkedText.indexOf('\r\n', index);
    if (nextNewline === -1) break;

    const chunkSizeHex = chunkedText.slice(index, nextNewline).trim().split(';')[0];
    const chunkSize = parseInt(chunkSizeHex, 16);
    if (isNaN(chunkSize) || chunkSize === 0) break;

    const chunkDataStart = nextNewline + 2;
    const chunkDataEnd = chunkDataStart + chunkSize;
    result += chunkedText.slice(chunkDataStart, chunkDataEnd);

    index = chunkDataEnd + 2;
  }

  return result;
}
