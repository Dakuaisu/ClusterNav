export const LIFETIME_MS = 12 * 3_600_000;

// Milliseconds that never go back. A phone's own clock may be corrected in the middle of a ride, and the browser's may
// stand still while the phone sleeps. Use wall time only to cover sleep.
export function createClock({ perfNow = () => performance.now(), wallNow = () => Date.now(), hidden = () => globalThis.document?.hidden } = {}) {
  let passed = 0, perf = perfNow(), wall = wallNow();
  let wasHidden = hidden();
  return {
    now() {
      const [newPerf, newWall] = [perfNow(), wallNow()];
      const elapsed = newPerf - perf;
      const asleep = wasHidden || (wasHidden === undefined && elapsed === 0);
      passed += Math.max(elapsed, asleep ? newWall - wall : 0, 0);
      wasHidden = hidden();
      [perf, wall] = [newPerf, newWall];
      return passed;
    },
  };
}
