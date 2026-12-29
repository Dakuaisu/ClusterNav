// Keeps the page's own files, so that a later visit opens at once and from one consistent set. A new version takes over
// when the page is next opened, never under an open one. The number comes from the files; test/sw.test.js names it.
const VERSION = "fbbfbae77db66450";
const SHELL = [
  "/join",
  "/join.css",
  "/manifest.webmanifest",
  "/app/base64.js",
  "/app/clock.js",
  "/app/codec.js",
  "/app/crypto.js",
  "/app/geo.js",
  "/app/invite.js",
  "/app/main.js",
  "/app/map.js",
  "/app/news.js",
  "/app/platform.js",
  "/app/position.js",
  "/app/roster.js",
  "/app/session.js",
  "/app/sketch.js",
  "/app/store.js",
  "/app/text.js",
  "/app/transport.js",
  "/app/ui.js",
  "/app/wakelock.js",
  "/icons/apple-touch-icon.png",
  "/icons/icon-192.png",
  "/icons/icon-512.png",
  "/icons/icon-maskable-512.png",
];
const CACHE = `shell-${VERSION}`;

self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(SHELL)));
});

self.addEventListener("activate", (event) => {
  event.waitUntil(caches.keys().then((names) =>
    Promise.all(names.filter((name) => name.startsWith("shell-") && name !== CACHE).map((name) => caches.delete(name)))));
});

// The address of a visit still carries the group's secret, so the cache only ever gets a path from the list above.
async function answer(path, request) {
  const cache = await caches.open(CACHE);
  return (await cache.match(path)) ?? fetch(request);
}

self.addEventListener("fetch", (event) => {
  const { request } = event, { origin, pathname } = new URL(request.url);
  if (request.method !== "GET" || origin !== self.location.origin) return;
  const path = SHELL.find((own) => own === pathname);
  if (path) event.respondWith(answer(path, request));
});
