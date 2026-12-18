const PAIRING_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
const PAIRING_CODE_LENGTH = 8;
const TOKEN_PREFIX = "rm_live_";
const TOKEN_BYTE_LENGTH = 32;

const textEncoder = new TextEncoder();

export function bytesToHex(data: ArrayBuffer | Uint8Array): string {
  const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
  let hex = "";
  for (const byte of bytes) {
    hex += byte.toString(16).padStart(2, "0");
  }
  return hex;
}

export async function sha256BytesHex(data: ArrayBuffer | Uint8Array): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", data);
  return bytesToHex(digest);
}

export async function sha256Hex(value: string): Promise<string> {
  return sha256BytesHex(textEncoder.encode(value));
}

export async function timingSafeEqualString(provided: string, expected: string): Promise<boolean> {
  const [providedHash, expectedHash] = await Promise.all([
    crypto.subtle.digest("SHA-256", textEncoder.encode(provided)),
    crypto.subtle.digest("SHA-256", textEncoder.encode(expected)),
  ]);
  return crypto.subtle.timingSafeEqual(providedHash, expectedHash);
}

function bytesToBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function generateBearerToken(): string {
  const bytes = new Uint8Array(TOKEN_BYTE_LENGTH);
  crypto.getRandomValues(bytes);
  return `${TOKEN_PREFIX}${bytesToBase64Url(bytes)}`;
}

export function formatPairingCode(raw: string): string {
  return `${raw.slice(0, 4)}-${raw.slice(4)}`;
}

export function generatePairingCode(): { raw: string; formatted: string } {
  const alphabetLen = PAIRING_ALPHABET.length;
  const maxUnbiased = Math.floor(256 / alphabetLen) * alphabetLen;
  const chars: string[] = [];
  const randomBuf = new Uint8Array(16);

  while (chars.length < PAIRING_CODE_LENGTH) {
    crypto.getRandomValues(randomBuf);
    for (const byte of randomBuf) {
      if (byte >= maxUnbiased) continue;
      chars.push(PAIRING_ALPHABET[byte % alphabetLen]);
      if (chars.length === PAIRING_CODE_LENGTH) break;
    }
  }

  const raw = chars.join("");
  return { raw, formatted: formatPairingCode(raw) };
}

export function normalizePairingCode(input: unknown): string | null {
  if (typeof input !== "string") return null;
  const normalized = input.replace(/[\s-]+/g, "").toUpperCase();
  if (!/^[A-Z0-9]{8}$/.test(normalized)) {
    return null;
  }
  return normalized;
}
