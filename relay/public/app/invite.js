import { fromBase64 } from "./base64.js";

// The group's key is after the '#', which browsers never send to a server. Chat apps add a full stop or a bracket.
export const FRAGMENT = /^#([A-Za-z0-9_-]{22})(?![A-Za-z0-9_-])/;
// The app's own pattern, for a link pasted with whatever was written around it.
const LINK = /(?:https:\/\/([a-z0-9.-]+)\/join|n250ride:\/\/group)\/?(?:\?([^#\s]*))?(?:#([a-z0-9_-]*))?/gi;
const RELAY = /(?:^|&)relay=([a-z0-9.-]+)/i;

export function parseFragment(hash) {
  return hash.match(FRAGMENT)?.[1] ?? null;
}

// Takes the secret out of the address, where a screenshot, the history or a shared page would show it. Null for an
// invitation that lost its end, undefined when there was none.
export function takeFragment(location, history) {
  const { hash } = location;
  if (!hash) return undefined;
  history.replaceState(null, "", "/join");
  return parseFragment(hash);
}

// Null unless it is the 22 characters of 16 bytes. The last one has bits to spare, which count for nothing.
export function secretBytes(secret) {
  if (!/^[A-Za-z0-9_-]{22}$/.test(secret)) return null;
  return fromBase64(`${secret.replaceAll("-", "+").replaceAll("_", "/")}==`);
}

export function appLink(host, secret) {
  return `n250ride://group?relay=${host}#${secret}`;
}

export function inviteLink(host, secret) {
  return `https://${host}/join#${secret}`;
}

// The first complete invitation in a message. Without one, a page called "join" is about a group only on the own host.
export function findInvite(text, ownHost) {
  let incomplete = false;
  for (const [, host, query, secret] of text.matchAll(LINK)) {
    if (secret && secretBytes(secret)) {
      return { kind: "invitation", secret, relay: (host ?? query?.match(RELAY)?.[1])?.toLowerCase() ?? null };
    }
    incomplete ||= host ? host.toLowerCase() === ownHost.toLowerCase() : Boolean(secret);
  }
  return incomplete ? { kind: "incomplete" } : null;
}
