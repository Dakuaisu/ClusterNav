import assert from "node:assert/strict";
import { test } from "node:test";
import { bearing, distance, formatDistance, gap, layout } from "../public/app/geo.js";
import { createNews } from "../public/app/news.js";
import { createRoster } from "../public/app/roster.js";
import { detail, noteLabel, noteText, titled } from "../public/app/text.js";

const S = 1_000, MIN = 60 * S, HOUR = 60 * MIN, T = 10 * HOUR;
const at = (north, east = 0) => ({ latitude: north / 111_194.93, longitude: east / 111_194.93 });
const ravi = "11111111-2222-4333-8444-555555555555", asha = "22222222-2222-4333-8444-555555555555";
let sent = 0;
const message = (more = {}) => ({ rider: ravi, sent: ++sent, name: "Ravi", position: { at: at(0), accuracy: 5, age: 0, speed: 10 }, ...more });
const nameless = (more) => { const { position, ...rest } = message(more); return rest; };
const kinds = (events) => events.map(({ kind }) => kind);
const note = (kind, id = crypto.randomUUID()) => ({ id, kind });

test("a rider is live for 25 seconds, then shown where they were last seen", () => {
  const roster = createRoster();
  assert.deepEqual(roster.receive(message(), 0, T), [{ kind: "joined", rider: ravi, name: "Ravi" }]);
  assert.equal(roster.riders(T + 25 * S)[0].stale, false);
  const [seen] = roster.riders(T + 26 * S);
  assert.ok(seen.stale && seen.position.at.latitude === 0);
  assert.equal(detail(seen), "Seen 26 s ago");
  assert.equal(detail(roster.riders(T + 125 * S)[0]), "Seen 2 min ago");
});

test("age counts the relay's hold and the sender's delay, never the sender's clock", () => {
  const roster = createRoster();
  roster.receive(message({ sent: 5, position: { at: at(0), accuracy: 5, age: 4 } }), 10 * S, T);
  assert.equal(roster.riders(T)[0].age, 14 * S);
  assert.equal(roster.riders(T)[0].quiet, 10 * S);
  assert.equal(roster.riders(T - HOUR)[0].age, 0, "never from the future");
  assert.deepEqual(createRoster().receive(message(), HOUR, T), [], "held for an hour, it brings nobody back");
});

test("older and repeated messages are ignored, also after a goodbye", () => {
  const roster = createRoster(), first = message(), second = message({ name: "Ravi K" });
  roster.receive(second, 0, T);
  assert.deepEqual(roster.receive(first, 0, T), []);
  assert.deepEqual(roster.receive({ ...second, name: "Mallory" }, 0, T), []);
  assert.equal(roster.riders(T)[0].name, "Ravi K");
  const late = message();
  assert.deepEqual(roster.receive(nameless({ leaving: true }), 0, T), [{ kind: "left", rider: ravi, name: "Ravi K" }]);
  assert.deepEqual(roster.receive(late, 0, T), [], "still on its way when they left");
  assert.equal(roster.riders(T).length, 0);
  assert.deepEqual(roster.receive(nameless({ rider: asha, leaving: true }), 0, T), [], "nobody knew them");
  assert.deepEqual(kinds(roster.receive(message(), 0, T)), ["joined"], "but they can come back");
});

test("capitals and small letters name the same rider", async () => {
  const { decodeMessage } = await import("../public/app/codec.js");
  const roster = createRoster(), id = "0f8fad5b-d9cb-469f-a165-70867728950e";
  const read = (rider) => decodeMessage(new TextEncoder().encode(JSON.stringify({ v: 1, rider, sent: ++sent, name: "Meera" })), T);
  roster.receive(read(id), 0, T);
  roster.receive(read(id.toUpperCase()), 0, T);
  assert.equal(roster.riders(T).length, 1);
});

test("a message without a position keeps the last one", () => {
  const roster = createRoster();
  roster.receive(message(), 0, T);
  roster.receive(nameless({ role: "sweep" }), 0, T + 20 * S);
  let [rider] = roster.riders(T + 20 * S);
  assert.deepEqual([rider.position.at, rider.age, rider.quiet, rider.role], [at(0), 20 * S, 0, "sweep"]);
  roster.receive(message(), 0, T + 22 * S);
  [rider] = roster.riders(T + 22 * S);
  assert.deepEqual([rider.age, rider.role], [0, undefined], "a role that isn't repeated is over");
});

test("somebody without a position who falls silent is shown as not heard", () => {
  const roster = createRoster();
  roster.receive(nameless(), 0, T);
  const text = (after) => detail(roster.riders(T + after)[0]);
  assert.deepEqual([text(0), text(25 * S), text(26 * S), text(3 * MIN)],
    ["No position yet", "No position yet", "Not heard for 26 s", "Not heard for 3 min"]);
});

test("standing for a minute counts as stopped", () => {
  const roster = createRoster();
  const stand = (seconds, metres = 0, speed = 0) => {
    roster.receive(message({ position: { at: at(metres), accuracy: 5, age: 0, speed } }), 0, T + seconds * S);
    return roster.riders(T + seconds * S)[0].stopped;
  };
  assert.equal(stand(0, 0, 10), false);
  for (const seconds of [10, 20, 30, 40, 50, 60]) assert.equal(stand(seconds), false, `${seconds}`);
  assert.equal(stand(70, 20), true, "since 10, within 30 metres");
  assert.equal(detail(roster.riders(T + 70 * S)[0]), "stopped 1 min");
  assert.equal(stand(80, 60), false, "moved on");
  for (const seconds of [90, 100, 110, 120, 130, 140]) stand(seconds, 60);
  assert.equal(stand(150, 60), true);
  assert.equal(stand(200, 60), false, "out of sight for so long, they may have been anywhere");
  assert.equal(roster.riders(T + 230 * S)[0].stopped, false, "nobody knows how long somebody without signal has stood");
});

test("a note is shown once, and only while it is fresh", () => {
  const roster = createRoster(), fuel = note("fuel");
  assert.deepEqual(roster.receive(message({ note: fuel }), 0, T).slice(1), [{ kind: "note", rider: ravi, name: "Ravi", note: "fuel" }]);
  assert.deepEqual(roster.receive(message({ note: fuel }), 0, T), []);
  assert.deepEqual(roster.receive(message({ note: note("wait") }), 60 * S, T), [], "for somebody else's moment");
  assert.deepEqual(roster.receive(message({ note: note("coffee") }), 0, T), [], "from a newer app");
  assert.deepEqual(kinds(roster.receive(message({ note: note("help") }), 599 * S, T)), ["note"], "a call for help lasts longer");
  assert.deepEqual(kinds(roster.receive(message({ note: note("allGood") }), 599 * S, T)), ["note"], "and so does its end");
  assert.deepEqual(roster.receive(message({ note: note("allGood") }), 599 * S, T), [], "but not all good about nothing");
});

test("a call for help stays until it is taken back or dismissed", () => {
  const news = createNews(), help = (rider, name) => ({ kind: "note", rider, name, note: "help" });
  news.handle({ kind: "joined", rider: asha, name: "" }, T);
  assert.deepEqual(news.banner(T + 7 * S), { lines: ["A rider joined"], urgent: false });
  assert.equal(news.banner(T + 8 * S), null);
  news.handle(help(ravi, "Ravi"), T);
  news.handle(help(asha, "Asha"), T);
  news.handle(help(ravi, "Ravi"), T);
  news.handle({ kind: "meet", name: "Ravi" }, T);
  news.say("Sent: wait for me", T);
  assert.deepEqual(news.banner(T + HOUR), { lines: ["Ravi: needs help", "Asha: needs help"], urgent: true });
  news.handle({ kind: "note", rider: ravi, name: "Ravi", note: "allGood" }, T);
  assert.deepEqual(news.banner(T), { lines: ["Asha: needs help"], urgent: true });
  news.handle({ kind: "note", rider: asha, name: "Asha", note: "allGood" }, T);
  assert.deepEqual(news.banner(T), { lines: ["Asha: all good"], urgent: false });
  news.handle(help(ravi, "Ravi"), T);
  news.dismissCalls();
  assert.equal(news.banner(T), null);
  const line = (event) => { news.handle(event, T); return news.banner(T).lines[0]; };
  assert.deepEqual([line({ kind: "left", name: "Ravi" }), line({ kind: "meet", name: "Ravi" }), line({ kind: "meetCleared", name: "" }), line({ kind: "plan", name: "Asha" })],
    ["Ravi left the group", "Ravi set a meeting point", "A rider called off the meeting point", "Asha shared a route to follow"]);
});

test("the newest meeting point wins and a called-off one clears it", () => {
  const roster = createRoster(), place = at(500), meet = (set, where = place) => ({ at: where, by: "Ravi", set });
  assert.deepEqual(kinds(roster.receive(message({ meet: meet(5, null) }), 0, T)), ["joined"], "there was none to call off");
  assert.deepEqual(roster.receive(message({ meet: meet(10) }), 0, T), [{ kind: "meet", name: "Ravi" }]);
  assert.deepEqual(roster.receive(message({ meet: { ...meet(10), at: at(900) } }), 0, T), []);
  assert.deepEqual([roster.receive(message({ meet: meet(9) }), 0, T), roster.meet.at], [[], place]);
  assert.deepEqual(roster.receive(message({ meet: meet(11, null) }), 0, T), [{ kind: "meetCleared", name: "Ravi" }]);
  assert.deepEqual(roster.meet, meet(11, null), "still told to whoever hasn't heard");
  assert.deepEqual(roster.setMeet(at(100), "Me", 3), { at: at(100), by: "Me", set: 12 }, "beats a clock that runs ahead");
  assert.equal(roster.setMeet(null, "Me", 50).set, 50);
});

test("a plan stays between messages and the newest wins", () => {
  const roster = createRoster(), plan = (set, label) => ({ places: [{ at: at(0), label }], by: "Ravi", set });
  assert.deepEqual(roster.receive(message({ plan: plan(10, "Nandi") }), 0, T).slice(1), [{ kind: "plan", name: "Ravi" }]);
  roster.receive(message(), 0, T);
  assert.deepEqual([roster.receive(message({ plan: plan(10, "Ooty") }), 0, T), roster.receive(message({ plan: plan(9, "Ooty") }), 0, T)], [[], []]);
  assert.equal(roster.plan.places[0].label, "Nandi");
  roster.receive(message({ plan: plan(11, "Ooty") }), 0, T);
  assert.equal(roster.plan.places[0].label, "Ooty");
});

test("riders unheard for an hour are forgotten", () => {
  const roster = createRoster();
  roster.receive(message(), 0, T);
  roster.receive(message({ rider: asha, name: "Asha" }), 0, T + MIN);
  roster.prune(T + HOUR - 1);
  assert.equal(roster.riders(T).length, 2);
  roster.prune(T + HOUR);
  assert.deepEqual(roster.riders(T).map(({ name }) => name), ["Asha"]);
  for (let i = 0; i < 40; i++) roster.receive(message({ rider: crypto.randomUUID(), name: `R${i}` }), 0, T + 2 * MIN + i);
  const names = roster.riders(T).map(({ name }) => name);
  assert.ok(names.length === 32 && !names.includes("Asha") && names.includes("R39"), "a full list forgets whoever was heard longest ago");
});

test("the list is in name order, with lead and sweep named", () => {
  const roster = createRoster();
  for (const [rider, name, role] of [[ravi, "Ravi", "lead"], [asha, "Asha", "sweep"], [crypto.randomUUID(), "", undefined], [crypto.randomUUID(), "Ravi", undefined]]) {
    roster.receive(message({ rider, name, role }), 0, T);
  }
  const riders = roster.riders(T);
  assert.deepEqual(riders.map(titled), ["A rider", "Asha · Sweep", "Ravi · Lead", "Ravi"]);
  assert.deepEqual(riders.map(({ slot }) => slot), [2, 1, 0, 3]);
  roster.receive(nameless({ rider: asha, leaving: true }), 0, T);
  roster.receive(message({ rider: crypto.randomUUID(), name: "Zoya" }), 0, T);
  assert.equal(roster.riders(T).at(-1).slot, 1, "the smallest colour that is free");
});

test("distances and ages read as the app writes them", () => {
  assert.deepEqual([-20, 4, 994, 995, 999.9, 1_240].map(formatDistance), ["0 m", "0 m", "990 m", "1.0 km", "1.0 km", "1.2 km"]);
  assert.ok(Math.abs(distance(at(0), at(1_000)) - 1_000) < 0.5);
  assert.deepEqual([at(100), at(0, 100), at(-100), at(0, -100)].map((to) => Math.round(bearing(at(0), to))), [0, 90, 180, 270]);
  const riding = { at: at(0), speed: 10, course: 350 }, roster = createRoster();
  const text = (me, metres, east) => {
    roster.receive(message({ position: { at: at(metres, east), accuracy: 5, age: 0, speed: 10 } }), 0, T);
    const [rider] = roster.riders(T);
    return detail(rider, me && gap(me, rider.position.at));
  };
  assert.deepEqual([text(riding, 500), text(riding, -1_200), text(riding, 0, 300), text(riding, 20), text({ at: at(0) }, 500), text(null, 500)],
    ["500 m ahead", "1.2 km behind", "300 m away", "With you", "500 m away", "On the map"]);
  assert.equal(gap({ ...riding, speed: 2.9 }, at(500)).side, null, "standing, nobody is ahead");
  assert.deepEqual([noteLabel("goOn"), noteText("goOn"), noteLabel("coffee")], ["Go on without me", "go on without me", undefined]);
});

test("the places of a group fit into a picture", () => {
  const { points, metresPerPixel } = layout([at(0), at(3_000, 4_000)], 400, 300, 32);
  for (const { x, y } of points) assert.ok(x >= 31.9 && x <= 368.1 && y >= 31.9 && y <= 268.1, `${x} ${y}`);
  assert.ok(points[1].y < points[0].y && points[1].x > points[0].x, "north is up");
  assert.ok(Math.abs(Math.hypot(points[1].x - points[0].x, points[1].y - points[0].y) * metresPerPixel - 5_000) < 10);
  const one = layout([at(0), at(0)], 400, 300, 32);
  assert.ok(one.metresPerPixel * 400 >= 600 && one.points.every(({ x, y }) => Math.round(x) === 200 && Math.round(y) === 150));
  assert.deepEqual(layout([], 400, 300, 32).points, []);
});
