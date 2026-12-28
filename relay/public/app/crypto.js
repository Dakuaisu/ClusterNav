import { fromBase64, toBase64 } from "./base64.js";

// The relay ends the connection over anything that doesn't match, or is longer.
export const SEALED = /^(?:[A-Za-z0-9+/]{4}){9,}(?:[A-Za-z0-9+/]{4}|[A-Za-z0-9+/]{3}=|[A-Za-z0-9+/]{2}==)$/;
export const MAX_SEALED = 2048;
const NONCE = 12;

const material = (secret) => crypto.subtle.importKey("raw", secret, "HKDF", false, ["deriveBits", "deriveKey"]);
const hkdf = (info) => ({ name: "HKDF", hash: "SHA-256", salt: new Uint8Array(0), info: new TextEncoder().encode(info) });

export async function derive(secret, info, byteCount) {
  return new Uint8Array(await crypto.subtle.deriveBits(hkdf(info), await material(secret), byteCount * 8));
}

// The room is all the relay learns. The key stays in the browser and can't be read out, not even by this page.
export async function deriveGroup(secret) {
  const room = await derive(secret, "clusternav group room v1", 16);
  const key = await crypto.subtle.deriveKey(hkdf("clusternav group key v1"), await material(secret),
    { name: "AES-GCM", length: 256 }, false, ["encrypt", "decrypt"]);
  return { room: [...room].map((byte) => byte.toString(16).padStart(2, "0")).join(""), key };
}

// A nonce is given only by tests. Using one twice would give the group's messages away.
export async function seal(key, bytes, nonce = crypto.getRandomValues(new Uint8Array(NONCE))) {
  const sealed = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce }, key, bytes));
  const combined = new Uint8Array(NONCE + sealed.length);
  combined.set(nonce);
  combined.set(sealed, NONCE);
  return toBase64(combined);
}

// Null for whatever this group's key didn't seal.
export async function open(key, text) {
  if (text.length > MAX_SEALED || !SEALED.test(text)) return null;
  const combined = fromBase64(text);
  if (!combined) return null;
  try {
    const iv = combined.subarray(0, NONCE);
    return new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv }, key, combined.subarray(NONCE)));
  } catch {
    return null;
  }
}

// A sealed message begins with its random nonce, which tells it apart.
export const messageId = (text) => text.slice(0, 16);
