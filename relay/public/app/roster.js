import { distance } from "./geo.js";
import { NOTE_KINDS } from "./text.js";

// The app's rules, in milliseconds and metres. Two friends must not see two different groups.
const STALE_MS = 25_000;
const STOPPED_MS = 60_000;
const FORGET_MS = 3_600_000;
// Notes older than this were for someone else's moment, except a call for help.
const NOTE_MS = 60_000;
const HELP_MS = 600_000;
const MAX_RIDERS = 32;
const MAX_NOTES = 10;
const MOVED_M = 30;
const RIDING_MPS = 3;

// The other riders, as far as their messages say. `now` is the page's own clock, see clock.js.
export function createRoster() {
  const known = new Map();
  // Whose older messages may still be on their way. The last ones are enough.
  let departed = [];
  let meet = null, plan = null;
  const hazards = new Map();

  function newcomer(message, heardAt, measuredAt) {
    if (known.size >= MAX_RIDERS) {
      // A group is only half as large, so the others have left without a word.
      const [quietest] = [...known.values()].sort((a, b) => a.heardAt - b.heardAt);
      known.delete(quietest.id);
    }
    const taken = new Set([...known.values()].map(({ slot }) => slot));
    let slot = 0;
    while (taken.has(slot)) slot += 1;
    return { id: message.rider, slot, measuredAt, heardAt, notes: [], needsHelp: false };
  }

  function move(rider, position, measuredAt) {
    const moved = !rider.anchor || distance(rider.anchor, position.at) > Math.max(MOVED_M, position.accuracy);
    Object.assign(rider, { position, measuredAt });
    if (moved || (position.speed ?? 0) > RIDING_MPS) Object.assign(rider, { anchor: position.at, stoppedSince: undefined });
    else rider.stoppedSince ??= measuredAt;
  }

  // The note's kind if it is news, and still fresh enough to be told.
  function heardNote(rider, { id, kind }, heldMs) {
    if (rider.notes.includes(id)) return null;
    rider.notes = [...rider.notes, id].slice(-MAX_NOTES);
    if (!NOTE_KINDS.includes(kind)) return null;
    const aboutHelp = kind === "help" || (kind === "allGood" && rider.needsHelp);
    if (heldMs >= (aboutHelp ? HELP_MS : NOTE_MS)) return null;
    if (aboutHelp) rider.needsHelp = kind === "help";
    return kind;
  }

  return {
    // What there is to tell about a message, in order.
    receive(message, heldMs, now) {
      if (heldMs >= FORGET_MS) return [];
      const left = departed.findLast(({ rider }) => rider === message.rider);
      if (left && message.sent <= left.sent) return [];
      let rider = known.get(message.rider);
      if (rider && message.sent <= rider.sent) return [];
      if (message.leaving) {
        if (!rider) return [];
        departed = [...departed, { rider: rider.id, sent: message.sent }].slice(-MAX_RIDERS);
        known.delete(rider.id);
        return [{ kind: "left", rider: rider.id, name: rider.name }];
      }
      const events = [], heardAt = now - heldMs, measuredAt = heardAt - (message.position?.age ?? 0) * 1_000;
      if (rider) {
        // Without signal or GPS for a while, they may have been somewhere else in between.
        if (measuredAt - rider.measuredAt > STALE_MS) rider.anchor = undefined;
      } else {
        rider = newcomer(message, heardAt, measuredAt);
        known.set(rider.id, rider);
        events.push({ kind: "joined", rider: rider.id, name: message.name });
      }
      Object.assign(rider, { sent: message.sent, heardAt, name: message.name, role: message.role });
      if (message.position) move(rider, message.position, measuredAt);
      for (const pin of message.hazards ?? []) {
        const expires = heardAt + (1800 - pin.age) * 1000;
        if (expires <= now || hazards.has(pin.id)) continue;
        hazards.set(pin.id, { ...pin, expires });
        if (hazards.size > 64) {
          const oldest = [...hazards.values()].reduce((a, b) => a.expires < b.expires ? a : b);
          hazards.delete(oldest.id);
        }
      }
      const note = message.note && heardNote(rider, message.note, heldMs);
      if (note) events.push({ kind: "note", rider: rider.id, name: rider.name, note });
      // It comes only in some messages, and is never withdrawn.
      if (message.plan && message.plan.set > (plan?.set ?? 0)) {
        plan = message.plan;
        events.push({ kind: "plan", name: plan.by });
      }
      if (message.meet && message.meet.set > (meet?.set ?? 0)) {
        const had = Boolean(meet?.at);
        meet = message.meet;
        if (meet.at) events.push({ kind: "meet", name: meet.by }); else if (had) events.push({ kind: "meetCleared", name: meet.by });
      }
      return events;
    },

    riders(now) {
      return [...known.values()].sort((a, b) => (a.name === b.name ? a.slot - b.slot : a.name < b.name ? -1 : 1))
        .map(({ id, name, role, slot, position, measuredAt, heardAt, stoppedSince }) => {
          const age = Math.max(now - measuredAt, 0), stale = age > STALE_MS;
          const stoppedFor = stale || stoppedSince === undefined ? 0 : now - stoppedSince;
          return { id, name, role, slot, position, age, stale, stopped: stoppedFor >= STOPPED_MS, stoppedFor, quiet: now - heardAt };
        });
    },

    // Also one that was called off: its `at` is null, and friends who haven't heard still have to.
    get meet() { return meet; },
    get plan() { return plan; },
    get hazards() { return [...hazards.values()]; },

    // This page's rider set or called off the meeting point. It must beat one from a clock that runs ahead.
    setMeet(at, by, stamp) {
      meet = { at, by, set: Math.max(stamp, (meet?.set ?? 0) + 1) };
      return meet;
    },

    prune(now) {
      for (const [id, pin] of hazards) if (pin.expires <= now) hazards.delete(id);
      for (const [id, { heardAt }] of known) if (now - heardAt >= FORGET_MS) known.delete(id);
    },
  };
}
