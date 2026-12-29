import assert from "node:assert/strict";
import { test } from "node:test";
import { noteTapped } from "../public/app/ui.js";

function tapped(kind, { answer = true, isSharing = true } = {}) {
  const asked = [], said = [];
  const done = noteTapped(kind, { isSharing, confirm: async (lines) => { asked.push(lines); return answer; }, say: (note) => { said.push(note); return true; } });
  return done.then((taken) => ({ taken, asked, said }));
}

test("a call for help is sent only after it is confirmed", async () => {
  assert.deepEqual(await tapped("help"), { taken: true, asked: [["Tell everyone you need help?"]], said: ["help"] });
  assert.deepEqual(await tapped("help", { answer: false }), { taken: false, asked: [["Tell everyone you need help?"]], said: [] });
  for (const kind of ["fuel", "wait", "pullOver", "goOn", "allGood"]) {
    assert.deepEqual(await tapped(kind), { taken: true, asked: [], said: [kind] }, "one tap is enough");
  }
});

test("somebody who shares no position is told that friends won't see where they are", async () => {
  const { asked } = await tapped("help", { isSharing: false });
  assert.deepEqual(asked, [["Tell everyone you need help?", "Your position is not shared, so friends won't see where you are."]]);
});
