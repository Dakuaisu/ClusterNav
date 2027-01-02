import { toPosition } from "./codec.js";

const ASK_AGAIN_MS = 10_000;
const ROUGH_M = 1_000;
const REFUSED = 1;
const kilometres = ({ accuracy }) => Math.round(accuracy / 1_000);

// Follows the phone's position while the page is open. A browser that reports only movement is asked again, or friends
// would see somebody who stands still as lost. `onProblem` gets null once there is none.
export function watch({ geolocation, timers, now, isVisible, onFix, onProblem }) {
  let isOver = false, watching, again = null, askedAt = -ASK_AGAIN_MS;

  function wait() {
    if (isOver) return;
    timers.clearTimeout(again);
    again = timers.setTimeout(() => { ask(); wait(); }, ASK_AGAIN_MS);
  }

  function ask() {
    if (isOver || !isVisible() || now() - askedAt < ASK_AGAIN_MS / 2) return;
    askedAt = now();
    geolocation.getCurrentPosition(fixed, failed, { enableHighAccuracy: true, maximumAge: 0, timeout: 30_000 });
  }

  function fixed({ coords, timestamp }) {
    if (isOver) return;
    wait();
    // Taken apart, because browsers hand out an object that can't be copied.
    const { latitude, longitude, accuracy, speed, heading } = coords;
    const fix = { coords: { latitude, longitude, accuracy, speed, heading }, timestamp };
    if (!toPosition(fix.coords, timestamp, timestamp)) {
      if (!Number.isFinite(accuracy)) return onProblem({ isOver: false, text: "Waiting for GPS" });
      return onProblem({ isOver: false,
        text: `Your position is too rough to share (about ${kilometres(coords)} km). Turn on precise location for this browser.` });
    }
    onFix(fix);
    onProblem(accuracy > ROUGH_M
      ? { isOver: false, text: `Only an approximate position is being shared (about ${kilometres(coords)} km).` } : null);
  }

  function failed({ code }) {
    if (isOver) return;
    if (code !== REFUSED) return onProblem({ isOver: false, text: "Waiting for GPS" });
    stop();
    onProblem({ isOver: true,
      text: "Location access is off for this page. Allow it in the browser's settings, then tap Share my position again." });
  }

  function stop() {
    isOver = true;
    timers.clearTimeout(again);
    if (watching !== undefined) geolocation.clearWatch(watching);
    watching = undefined;
  }

  try {
    watching = geolocation.watchPosition(fixed, failed, { enableHighAccuracy: true, maximumAge: 5_000, timeout: 30_000 });
  } catch { failed({ code: REFUSED }); }
  if (isOver) { stop(); return null; }
  wait();
  return { stop, refresh: ask };
}
