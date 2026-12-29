export const LIFETIME_MS = 12 * 3_600_000;

// Milliseconds that never go back. A phone's own clock may be corrected in the middle of a ride, and the browser's may
// stand still while the phone sleeps. Whichever has moved further is right, or at worst shows a friend as older.
export function createClock({ perfNow = () => performance.now(), wallNow = () => Date.now() } = {}) {
  let passed = 0, perf = perfNow(), wall = wallNow();
  return {
    now() {
      const [newPerf, newWall] = [perfNow(), wallNow()];
      passed += Math.max(newPerf - perf, newWall - wall, 0);
      [perf, wall] = [newPerf, newWall];
      return passed;
    },
  };
}
