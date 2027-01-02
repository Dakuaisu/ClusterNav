import assert from "node:assert/strict";
import { test } from "node:test";
import { createClock } from "../public/app/clock.js";
import { createHarness, createTime } from "./support/fakes.js";
import { scene } from "../public/app/sketch.js";

test("bad pins don't hide a valid one, and leaving doesn't remove it early", async () => {
  const h = await createHarness().online();
  const pin = { id: crypto.randomUUID(), kind: "water", age: 1790, at: { latitude: 12, longitude: 77 } };
  await h.hear({ rider: asha, name: "Asha", sent: 1, hazards: [null, { ...pin, kind: "unknown" }, pin] }, 5000);
  await h.hear({ rider: asha, name: "Asha", sent: 2, hazards: [{ ...pin, age: 0 }] });
  await h.hear({ rider: asha, name: "Asha", sent: 3, leaving: true });
  const marks = () => scene([], null, null, null, h.session.view().hazards).marks;
  assert.equal(marks().length, 1);
  assert.equal(marks()[0].label, "Water");
  await h.pass(5);
  assert.equal(marks().length, 0);
});

test("a failed update does not block the next rider message", async () => {
  let fail = false;
  const h = await createHarness({ onChange() { if (fail) throw new Error("update failed"); } }).online();
  fail = true;
  await h.hear({ rider: asha, name: "Asha", sent: 1 });
  fail = false;
  await h.hear({ rider: asha, name: "Asha B", sent: 2 });
  assert.equal(h.session.view().riders[0].name, "Asha B");
});

test("a failed send doesn't stop a later call for help", async () => {
  let attempts = 0;
  const h = createHarness({ connect: (on) => ({ state: "online", start: on.open, tick() {},
    send() { if (++attempts === 1) throw new Error("closed"); return true; } }) });
  h.session.start();
  await h.settle();
  h.session.say("help");
  await h.pass(2);
  assert.equal(attempts, 2);
});

test("the ride is not offered again until the goodbye is saved", async () => {
  let finish;
  const h = await createHarness({ store: { saveRide: () => new Promise((resolve) => { finish = resolve; }) } }).online();
  const leaving = h.session.leave();
  assert.equal(h.session.view().ended, false);
  finish();
  await leaving;
  assert.equal(h.session.view().ended, true);
});

test("an unknown speed is moving and an old fix cannot set a meeting point", async () => {
  const h = await createHarness().online();
  h.session.share(h.fix(NaN));
  await h.pass(2);
  await h.sent();
  await h.pass(2);
  assert.equal((await h.sent()).length, 1);
  await h.pass(30);
  assert.equal(h.session.meetHere(), false);
});

const asha = "11111111-2222-4333-8444-555555555555", HOUR = 3_600;
const names = (messages) => messages.map((message) => Object.keys(message).sort().join(" "));

test("nothing is sent before joining, and a watcher sends only a name", async () => {
  const h = createHarness();
  assert.equal(h.sockets.all.length, 0);
  h.session.tick();
  await h.settle();
  assert.equal(h.sockets.all.length, 0);
  await h.online();
  await h.pass(20);
  const sent = await h.sent();
  assert.ok(sent.length >= 2);
  assert.deepEqual([...new Set(names(sent))], ["name rider sent"]);
  assert.equal(sent[0].name, "Meera");
});

test("a message goes at once on connecting, then every ten seconds while watching", async () => {
  const h = createHarness();
  h.session.start();
  h.sockets.last.open();
  assert.equal((await h.sent()).length, 1, "before the relay has said a word");
  h.sockets.last.say("relay 2");
  await h.pass(60);
  assert.equal((await h.sent()).length, 6);
});

test("a moving rider is heard every two seconds, a standing one every ten", async () => {
  const h = await createHarness().online();
  await h.sent();
  await h.pass(4);
  h.session.share(h.fix(10));
  const [first, ...rest] = await h.sent();
  assert.deepEqual([rest.length, first.position.speed, first.position.course], [0, 10, 90], "the first fix goes at once");
  await h.pass(20);
  assert.equal((await h.sent()).length, 10);
  h.session.share(h.fix(null, { heading: null }));
  await h.pass(20);
  assert.equal((await h.sent()).length, 10, "a phone that doesn't know its speed may be moving");
  h.session.share(h.fix(0.5));
  await h.pass(20);
  const standing = await h.sent();
  assert.equal(standing.length, 2);
  assert.equal(standing.at(-1).position.age, 20, "and says how old the fix is");
  h.session.share(h.fix(10, { accuracy: 25_000 }));
  await h.pass(10);
  assert.equal((await h.sent()).at(-1).position.accuracy, 5, "one that rough is not used");
  h.time.pass(300);
  h.session.stopSharing();
  const [off] = await h.sent();
  assert.ok(!off.position, "turning it off is told at once");
});

test("after sharing stops, messages carry no position", async () => {
  const h = await createHarness().online();
  h.session.share(h.fix());
  await h.pass(6);
  assert.ok((await h.sent()).at(-1).position && h.session.view().me);
  h.session.stopSharing();
  await h.pass(30);
  const sent = await h.sent();
  assert.ok(sent.length >= 3 && sent.every(({ position }) => position === undefined));
  assert.equal(h.session.view().me, null);
});

test("whatever waits for the relay goes every two seconds until it is confirmed", async () => {
  const h = await createHarness({ answers: false }).online();
  h.sockets.last.answer();
  await h.pass(4);
  await h.sent();
  assert.equal(h.session.say("wait"), true);
  assert.equal(h.session.view().banner.lines[0], "Sending: wait for me");
  await h.pass(10);
  const waiting = await h.sent();
  assert.equal(waiting.length, 6);
  assert.equal(new Set(waiting.map(({ note }) => note.id)).size, 1);
  h.sockets.last.answer();
  assert.equal(h.session.view().banner.lines[0], "Sent: wait for me");
  await h.pass(10);
  assert.equal((await h.sent()).length, 1, "then as before");
});

test("waiting is told only once it takes long", async () => {
  const h = await createHarness({ answers: false }).online();
  h.sockets.last.answer();
  await h.pass(2);
  h.session.say("wait");
  assert.equal(h.session.view().isWaiting, false, "a moment is normal");
  await h.pass(4);
  assert.equal(h.session.view().isWaiting, true);
  h.sockets.last.answer();
  assert.equal(h.session.view().isWaiting, false);
  h.sockets.last.end(1006);
  h.session.say("fuel");
  assert.equal(h.session.view().isWaiting, true, "without a connection it is known at once");
});

test("what waited goes with the first message of the next connection", async () => {
  const h = await createHarness({ answers: false }).online();
  await h.pass(2);
  h.session.say("fuel");
  await h.settle();
  h.sockets.last.end(1006);
  assert.equal(h.session.view().banner.lines[0], "Will send when you're back online: stopping for fuel");
  await h.sent();
  await h.pass(2);
  h.sockets.last.open();
  const [first] = await h.sent();
  assert.equal(first.note.kind, "fuel");
  h.sockets.last.answer();
  assert.equal(h.session.view().banner.lines[0], "Sent: stopping for fuel");
});

test("never more than five messages in a second", async () => {
  const h = await createHarness().online(), times = [], kinds = [];
  await h.pass(2);
  await h.sent();
  const look = async () => {
    for (const { note } of await h.sent()) {
      times.push(h.time.perfNow());
      kinds.push(note.kind);
    }
  };
  for (let i = 0; i < 41; i++) {
    h.session.say(i === 40 ? "goOn" : i % 2 ? "wait" : "fuel");
    if (i % 5 === 4) h.session.tick();
    await look();
    h.time.pass(50);
  }
  assert.ok(times.length >= 8);
  for (const from of times) assert.ok(times.filter((at) => at >= from && at < from + 1_000).length <= 5, `${times}`);
  await h.pass(2);
  await look();
  assert.equal(kinds.at(-1), "goOn", "the last one still goes");
});

test("a note is repeated for 45 seconds after the relay has it, a call for help for ten minutes", async () => {
  const h = await createHarness().online();
  await h.pass(2);
  h.session.say("wait");
  await h.pass(44);
  assert.equal((await h.sent()).at(-1).note.kind, "wait");
  await h.pass(12);
  assert.equal((await h.sent()).at(-1).note, undefined);
  h.session.say("help");
  await h.pass(590);
  assert.equal((await h.sent()).at(-1).note.kind, "help");
  await h.pass(20);
  assert.equal((await h.sent()).at(-1).note, undefined);
});

test("what never got out is given up after five minutes, but not a call for help", async () => {
  for (const [kind, still] of [["fuel", undefined], ["help", "help"]]) {
    const h = createHarness();
    h.session.start();
    h.session.say(kind);
    await h.pass(302);
    while (h.session.view().state !== "connecting") await h.pass(2);
    h.sockets.last.open();
    assert.equal((await h.sent())[0].note?.kind, still);
  }
});

test("a call for help goes on after another message", async () => {
  const h = await createHarness().online();
  await h.pass(2);
  h.session.say("help");
  await h.pass(4);
  const help = (await h.sent()).at(-1).note;
  h.session.say("wait");
  await h.pass(4);
  assert.equal((await h.sent()).at(-1).note.kind, "wait");
  await h.pass(54);
  assert.deepEqual((await h.sent()).at(-1).note, help, "with its old id, so it isn't announced again");
  h.session.say("allGood");
  await h.pass(60);
  assert.equal((await h.sent()).at(-1).note.kind, "allGood", "as long as the call would have lasted");
});

test("only all good replaces a call for help that hasn't got out", async () => {
  const h = await createHarness({ answers: false }).online();
  h.session.say("help");
  assert.equal(h.session.say("fuel"), false);
  assert.equal(h.session.view().banner.lines[0], "Still sending: needs help");
  assert.equal(h.session.say("allGood"), true);
  await h.pass(2);
  assert.equal((await h.sent()).at(-1).note.kind, "allGood");
});

test("a meeting point beats the one it replaces and is repeated in every message", async () => {
  const h = await createHarness().online();
  assert.equal(h.session.meetHere(), false, "nowhere to meet without a fix");
  const ahead = h.time.wallNow() + 3_600_000;
  await h.hear({ rider: asha, sent: 1, name: "Asha", meet: { at: { latitude: 13, longitude: 77 }, by: "Asha", set: ahead } });
  assert.deepEqual([h.session.view().meet.by, h.session.view().banner.lines[0]], ["Asha", "Asha set a meeting point"]);
  h.session.share(h.fix(0));
  await h.pass(2);
  await h.sent();
  assert.equal(h.session.meetHere(), true);
  await h.pass(30);
  const sent = await h.sent();
  assert.ok(sent.length >= 3 && sent.every(({ meet }) => meet.set === ahead + 1 && meet.by === "Meera" && meet.at.latitude === 12.97));
  h.session.callOffMeet();
  await h.pass(20);
  assert.deepEqual((await h.sent()).at(-1).meet, { at: null, by: "Meera", set: ahead + 2 });
});

test("the goodbye has no position", async () => {
  const h = await createHarness().online();
  h.session.share(h.fix());
  h.session.say("wait");
  await h.pass(4);
  await h.sent();
  const socket = h.sockets.last;
  await h.session.leave();
  h.answers = false;
  assert.deepEqual(names(await h.sent()), ["leaving name rider sent"]);
  assert.equal(socket.closedWith, 1000);
  assert.ok(h.session.view().ended && h.session.say("help") === false);
  await h.pass(20);
  assert.equal((await h.sent()).length, 0);
});

test("sent never goes back, also after a reload", async () => {
  const time = createTime(), h = await createHarness({ time }).online();
  h.session.share(h.fix());
  h.session.meetHere();
  await h.pass(30);
  const sent = (await h.sent()).map((message) => message.sent);
  assert.ok(sent.every((value, i) => i === 0 || value > sent[i - 1]));
  h.session.save();
  const kept = h.saves.at(-1);
  assert.deepEqual([kept.lastSent, kept.admitted, kept.name], [sent.at(-1), true, "Meera"]);
  assert.ok(h.saves.length >= 3 && h.saves.length <= 7, "not with every message");
  const behind = createTime(time.wallNow() - 600_000);
  const again = await createHarness({ time: behind, lastSent: kept.lastSent, admitted: true }).online();
  const [first] = await again.sent();
  assert.ok(first.sent > kept.lastSent + 14_000, "what was sent since it was written down counts too");
});

test("the ride ends after twelve hours", async () => {
  const time = createTime(), h = createHarness({ time, joinedAt: time.wallNow() - 11 * HOUR * 1_000 });
  await h.online();
  await h.pass(HOUR - 2);
  assert.equal(h.session.view().ended, false);
  await h.pass(4);
  await h.session.settled();
  const { ended, problem } = h.session.view();
  assert.deepEqual([ended, problem, h.saves.at(-1)], [true, "The group ride ended after 12 hours.", null]);
  assert.equal((await h.sent()).at(-1).leaving, true);
});

test("a short running interval on either side of sleep still counts the sleep", () => {
  let perf = 0, wall = 0, hidden = false;
  const clock = createClock({ perfNow: () => perf, wallNow: () => wall, hidden: () => hidden });
  hidden = true;
  clock.now();
  [perf, wall, hidden] = [20, 120_000, false];
  assert.equal(clock.now(), 120_000);
  wall += 3_600_000;
  assert.equal(clock.now(), 120_000);
});

test("a clock that stood still while the phone slept still ages the riders", async () => {
  const h = await createHarness().online();
  await h.hear({ rider: asha, sent: 1, name: "Asha", position: { at: { latitude: 13, longitude: 77 }, accuracy: 5, age: 0 } });
  assert.equal(h.session.view().riders[0].stale, false);
  h.time.sleep(120_000);
  assert.equal(h.session.view().riders[0].stale, true);
  let wall = 0, perf = 0;
  const clock = createClock({ perfNow: () => perf, wallNow: () => wall });
  [perf, wall] = [5_000, -3_600_000];
  assert.equal(clock.now(), 5_000, "a corrected clock doesn't make it go back");
  [perf, wall] = [7_000, 7_000];
  assert.equal(clock.now(), 7_000);
});

test("a full group is told once, and the ride is forgotten unless it was let in before", async () => {
  for (const [admitted, saves] of [[false, [null]], [true, []]]) {
    const h = createHarness({ admitted });
    h.session.start();
    h.saves.length = 0;
    h.sockets.last.end(4001);
    await h.settle();
    const { ended, problem } = h.session.view();
    assert.deepEqual([ended, problem, h.saves], [true, "That group already has 16 riders.", saves]);
  }
});

test("the page says so when the relay can't be reached or refuses it", async () => {
  const h = createHarness();
  h.session.start();
  for (const wait of [1, 2, 4, 8]) { h.sockets.last.end(1006); h.time.pass(wait * 1_000); }
  assert.equal(h.session.view().problem, null);
  h.sockets.last.end(1006);
  assert.match(h.session.view().problem, /^Can't reach the relay\. It may be over its daily limit\. The page keeps trying\.$/);
  h.time.pass(16_000);
  h.sockets.last.open();
  h.sockets.last.say("relay 2");
  assert.equal(h.session.view().problem, null);
  h.sockets.last.end(4002);
  h.time.pass(1_000);
  h.sockets.last.end(4002);
  assert.equal(h.session.view().problem, "The relay refused a message. Reload the page.");
});

test("the rider's own messages, given back by the relay, are nobody else", async () => {
  const h = await createHarness().online();
  await h.hear({ rider: "0f8fad5b-d9cb-469f-a165-70867728950e", sent: 1, name: "Meera" }, 5_000);
  assert.deepEqual(h.session.view().riders, []);
});
