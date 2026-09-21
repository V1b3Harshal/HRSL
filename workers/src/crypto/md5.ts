import { createHash, createHmac } from 'node:crypto';

export function md5Hex(data: string | Uint8Array): string {
  return createHash('md5').update(data).digest('hex');
}

export function hmacMd5Base64(keyBytes: Uint8Array, message: string): string {
  return createHmac('md5', keyBytes).update(message).digest('base64');
}
