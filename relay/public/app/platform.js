export const TOO_OLD = "This browser is too old for group rides. Use a current Chrome, Firefox or Safari (iOS 16.4 or later).";

// The app's link leads somewhere on an iPhone or iPad only. An iPad calls itself a Mac, but has a touch screen.
export function platform(userAgent, maxTouchPoints) {
  if (/iPhone|iPod|iPad/.test(userAgent) || (/Macintosh/.test(userAgent) && maxTouchPoints > 1)) return "apple";
  return /Android/.test(userAgent) ? "android" : "other";
}

// A browser inside a chat app may ask for no position, keep nothing, and end with the chat. A guess, for a hint only.
export function looksEmbedded(userAgent) {
  if (/FBAN|FBAV|Instagram|Line\/|MicroMessenger/.test(userAgent)) return true;
  if (/Android/.test(userAgent)) return userAgent.includes("; wv)");
  return /iPhone|iPod|iPad/.test(userAgent) && !userAgent.includes("Safari/");
}

// What the page can't do without.
export function missing(browser) {
  const needs = {
    "crypto.subtle": browser.crypto?.subtle,
    "crypto.randomUUID": browser.crypto?.randomUUID,
    "Intl.Segmenter": browser.Intl?.Segmenter,
    indexedDB: browser.indexedDB,
    WebSocket: browser.WebSocket,
    "navigator.locks": browser.navigator?.locks,
  };
  return Object.keys(needs).filter((name) => !needs[name]);
}
