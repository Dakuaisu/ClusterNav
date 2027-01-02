// Keeps the screen on while the page is in front. The browser lets go whenever the page is hidden, and the phone may
// refuse to save its battery, so it is asked again each time the page comes back.
export function createWakeLock({ wakeLock, document, onChange }) {
  let isWanted = false, lock = null, state = wakeLock ? "off" : "unsupported";

  function change(next) {
    state = next;
    onChange();
  }

  let request = 0;
  async function ask() {
    if (!wakeLock || !isWanted || lock || document.visibilityState !== "visible") return;
    const own = ++request;
    try {
      const given = await wakeLock.request("screen");
      if (own !== request || !isWanted || lock) return await given.release();
      lock = given;
      given.addEventListener("release", () => {
        if (lock !== given) return;
        lock = null;
        change("off");
      });
      change("on");
    } catch {
      if (own === request && isWanted) change("refused");
    }
  }

  document.addEventListener("visibilitychange", ask);
  return {
    get state() { return state; },
    async want(on) {
      isWanted = on;
      if (on) return ask();
      request += 1;
      if (lock) {
        const old = lock;
        lock = null;
        change("off");
        return old.release();
      }
      if (state === "refused") change("off");
    },
  };
}
