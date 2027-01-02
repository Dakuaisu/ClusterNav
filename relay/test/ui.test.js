import assert from "node:assert/strict";
import { test } from "node:test";
import { createUi, noteTapped } from "../public/app/ui.js";

test("changing groups clears every copy and invitation target", async () => {
  const element = () => ({ value: "old", href: "old", removeAttribute(key) { delete this[key]; }, addEventListener() {}, replaceChildren() {} });
  const fields = {};
  const getElementById = (id) => fields[id] ??= element();
  const ui = createUi({ getElementById, createElement: element }, {});
  ui.clearLinks();
  for (const id of ["open-first", "open-last", "other-relay-link"]) assert.equal(fields[id].href, undefined);
  for (const id of ["copy-link", "embedded-link", "paste"]) assert.equal(fields[id].value, "");
  getElementById("ask").open = true;
  assert.equal(await ui.confirm([]), false);
});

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
