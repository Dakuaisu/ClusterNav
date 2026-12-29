import assert from "node:assert/strict";
import { test } from "node:test";
import { fit, scaleBar, scene } from "../public/app/sketch.js";

const at = (latitude, longitude) => ({ latitude, longitude });
const rider = (more) => ({ id: "a", name: "Ravi", role: "lead", slot: 1, stale: false, stopped: false, position: { at: at(12.97, 77.59), speed: 10, course: 90 }, ...more });

test("only riders with a position are drawn, and a stale one has no heading", () => {
  const { marks } = scene([rider(), rider({ id: "b", name: "", role: undefined, stale: true }), rider({ id: "c", position: undefined }),
    rider({ id: "d", stopped: true, position: { at: at(13, 77), speed: 0, course: 90 } })], null, null, null);
  assert.deepEqual(marks.map(({ kind, label, slot, course, stale, stopped }) => [kind, label, slot, course, stale, stopped]), [
    ["rider", "Ravi · Lead", 1, 90, false, false], ["rider", "A rider", 1, undefined, true, false], ["rider", "Ravi · Lead", 1, undefined, false, true]]);
});

test("the meeting point, the shared route and the visitor are drawn with them", () => {
  const plan = { places: [{ at: at(13, 77), label: "Fuel" }, { at: at(13.4, 77.7), label: "" }], by: "Asha", set: 1 };
  const { marks } = scene([], { at: at(13.1, 77.1), by: "Asha", set: 1 }, plan, { at: at(12.9, 77.5), speed: 10, course: 45 });
  assert.deepEqual(marks.map(({ kind, label }) => [kind, label]), [["place", "Fuel"], ["place", ""], ["meet", "Meet here"], ["me", "You"]]);
  assert.deepEqual(marks.slice(0, 2).map(({ number }) => number), [1, 2]);
});

test("everyone fits inside the picture, also when they stand on one spot", () => {
  const inside = ({ points }) => points.every(({ x, y }) => x >= 31.9 && x <= 328.1 && y >= 31.9 && y <= 228.1);
  const far = scene([rider(), rider({ position: { at: at(13.4, 77.1) } }), rider({ position: { at: at(-33, 151) } })], null, null, null);
  assert.ok(inside(fit(far, 360, 260)));
  const together = fit(scene([rider(), rider()], null, null, null), 360, 260);
  assert.ok(inside(together) && together.metresPerPixel * 360 >= 600);
  assert.deepEqual(fit(scene([], null, null, null), 360, 260).points, []);
});

test("the scale bar has a round length that fits", () => {
  for (const metresPerPixel of [600 / 360, 3, 17, 250, 9_000]) {
    const { pixels, label } = scaleBar(metresPerPixel, 360);
    assert.ok(pixels > 20 && pixels <= 120, `${pixels}`);
    assert.match(label, /^[125]0* k?m$/);
  }
});
