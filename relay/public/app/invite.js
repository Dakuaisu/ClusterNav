// The group's key is after the '#', which browsers never send to a server. Chat apps add a full stop or a bracket.
export const FRAGMENT = /^#([A-Za-z0-9_-]{22})(?![A-Za-z0-9_-])/;

export function parseFragment(hash) {
  return hash.match(FRAGMENT)?.[1] ?? null;
}

export function appLink(host, secret) {
  return `n250ride://group?relay=${host}#${secret}`;
}
