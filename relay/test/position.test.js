import assert from "node:assert/strict";
import { test } from "node:test";
import { watch } from "../public/app/position.js";
import { createTime } from "./support/fakes.js";

test("immediate refusal leaves no watch or retry", () => {
  const time = createTime(), cleared = [], problems = [];
  const geolocation = { watchPosition(_, fail) { fail({ code: 1 }); return 8; }, clearWatch(id) { cleared.push(id); } };
  watch({ geolocation, timers: time.timers, onProblem: (problem) => problems.push(problem) });
  assert.deepEqual(cleared, [8]);
  assert.equal(problems[0].isOver, true);
  assert.deepEqual(time.waits(), []);
});

test("unknown accuracy is not a distance", () => {
  const p = phone();
  p.watching.fix({ coords: { latitude: 12, longitude: 77, accuracy: NaN }, timestamp: 1 });
  assert.doesNotMatch(p.problems[0].text, /NaN/);
});

function phone() {
  const time = createTime(), p = { time, visible: true, fixes: [], problems: [], asked: [], cleared: [] };
  const geolocation = {
    watchPosition: (fix, problem, options) => { p.watching = { fix, problem, options }; return 7; },
    clearWatch: (id) => p.cleared.push(id),
    getCurrentPosition: (fix, problem, options) => p.asked.push({ fix, problem, options, at: time.perfNow() }),
  };
  p.watch = watch({ geolocation, timers: time.timers, now: time.perfNow, isVisible: () => p.visible,
    onFix: (fix) => p.fixes.push(fix), onProblem: (problem) => p.problems.push(problem) });
  p.fix = (accuracy = 5) => ({ coords: { latitude: 12.97, longitude: 77.59, accuracy, speed: null, heading: null }, timestamp: time.wallNow() });
  return p;
}

test("a fix is asked for again when none came for ten seconds", () => {
  const p = phone();
  assert.deepEqual(p.watching.options, { enableHighAccuracy: true, maximumAge: 5_000, timeout: 30_000 });
  p.watching.fix(p.fix());
  p.time.pass(9_000);
  assert.equal(p.asked.length, 0);
  p.watching.fix(p.fix());
  p.time.pass(9_000);
  assert.equal(p.asked.length, 0, "the wait starts with each fix");
  p.time.pass(2_000);
  assert.deepEqual([p.asked.length, p.asked[0].options.maximumAge], [1, 0]);
  p.time.pass(30_000);
  assert.ok(p.asked.length >= 3 && p.asked.length <= 4, "at most every ten seconds");
  p.asked.at(-1).fix(p.fix());
  assert.equal(p.fixes.length, 3);
  p.visible = false;
  const before = p.asked.length;
  p.time.pass(60_000);
  assert.equal(p.asked.length, before, "a hidden page gets none anyway");
  p.visible = true;
  p.watch.refresh();
  assert.equal(p.asked.length, before + 1, "in front again it asks at once");
});

test("a refused permission stops sharing and says how to allow it", () => {
  const p = phone();
  p.watching.problem({ code: 1 });
  assert.deepEqual(p.cleared, [7]);
  assert.deepEqual(p.problems, [{ isOver: true, text: "Location access is off for this page. Allow it in the browser's settings, then tap Share my position again." }]);
  p.time.pass(60_000);
  p.watching.fix(p.fix());
  assert.deepEqual([p.asked.length, p.fixes.length, p.problems.length], [0, 0, 1], "and nothing comes after it");
});

test("no fix yet is no reason to stop", () => {
  const p = phone();
  for (const code of [2, 3]) p.watching.problem({ code });
  assert.deepEqual([p.cleared, p.problems.at(-1)], [[], { isOver: false, text: "Waiting for GPS" }]);
  p.watching.fix(p.fix());
  assert.equal(p.problems.at(-1), null);
});

test("a fix rougher than ten kilometres is not sent", () => {
  const p = phone();
  p.watching.fix(p.fix(12_400));
  assert.deepEqual([p.fixes.length, p.problems.at(-1).text], [0,
    "Your position is too rough to share (about 12 km). Turn on precise location for this browser."]);
  p.watching.fix(p.fix(3_200));
  assert.deepEqual([p.fixes.length, p.problems.at(-1).text], [1, "Only an approximate position is being shared (about 3 km)."]);
  p.watching.fix(p.fix(40));
  assert.deepEqual([p.fixes.length, p.problems.at(-1)], [2, null]);
});

test("after stopping, nothing more is asked or told", () => {
  const p = phone();
  p.watch.stop();
  p.watching.fix(p.fix());
  p.time.pass(60_000);
  assert.deepEqual([p.cleared, p.fixes.length, p.asked.length, p.time.waits()], [[7], 0, 0, []]);
});
