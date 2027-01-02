import { LIFETIME_MS } from "./clock.js";
import { buildMessage, cleanName, decodeMessage, encodeMessage, toPosition } from "./codec.js";
import { messageId, open, seal } from "./crypto.js";
import { createNews } from "./news.js";
import { createRoster } from "./roster.js";
import { noteText } from "./text.js";

export const TICK_MS = 2_000;
const IDLE_MS = 10_000;
const MOVING_MPS = 1;
// The relay drops more than five messages in a second.
const APART_MS = 250;
// A confirmation that takes longer than this is worth a word.
const PATIENCE_MS = 2_000;
const NOTE_MS = 45_000;
const HELP_MS = 600_000;
const UNSENT_NOTE_MS = 300_000;
const SAVE_EVERY_MS = 10_000;
// What may have been sent after the last time was written down.
const RELOAD_MS = 15_000;
const MAX_RECORDS = 30;

// One rider in one group, from joining to leaving. Everything it says is complete every time, so a lost message or a
// late joiner needs no catching up. `connect` makes the transport, `store` remembers the ride.
export function createSession({ group, rider, name, joinedAt, lastSent, admitted = false, clock, wallNow, connect, store, onChange }) {
  const roster = createRoster(), news = createNews(), by = cleanName(name);
  const endsAt = clock.now() + LIFETIME_MS - Math.max(wallNow() - joinedAt, 0);
  let last = lastSent === undefined ? 0 : lastSent + RELOAD_MS, savedLast = last, wasAdmitted = admitted;
  let ended = false, finished = false, isFull = false, problem = null;
  let fix = null, lastSend = null, owed = false;
  // `interrupted` is a call for help that goes on once the newer message is over.
  let note = null, interrupted = null, noteWaits = false, meetWaits = false, waitsSince = 0;
  // Sent on this connection while something in them was still waiting for the relay.
  let records = [];
  // Sealed and opened one after another, so that the order on the wire is the order of `sent`.
  let outgoing = Promise.resolve(), incoming = Promise.resolve();

  const transport = connect({ open: () => { send(); onChange(); }, frame: received, state: changed, full: refused });

  function save() {
    savedLast = last;
    return store.saveRide({ room: group.room, key: group.key, rider, name: by, joinedAt, lastSent: last, admitted: wasAdmitted });
  }

  function stamp() {
    last = Math.max(wallNow(), last + 1);
    return last;
  }

  // MARK: Sending

  const isOver = (old, now) => (old.provenAt === null
    ? !old.aboutHelp && now - old.writtenAt >= UNSENT_NOTE_MS
    : now - old.provenAt >= (old.aboutHelp ? HELP_MS : NOTE_MS));

  function forgetOldNote() {
    const now = clock.now();
    if (interrupted && isOver(interrupted, now)) interrupted = null;
    if (!note || !isOver(note, now)) return;
    [note, interrupted] = [interrupted, null];
    noteWaits = note !== null && note.provenAt === null;
  }

  const position = () => (fix ? toPosition(fix.coords, fix.timestamp, wallNow()) : null);

  function interval() {
    if (noteWaits || meetWaits) return TICK_MS;
    return fix && (position()?.speed ?? 2) > MOVING_MPS ? TICK_MS : IDLE_MS;
  }

  function send() {
    if (ended || transport.state !== "online") return;
    [lastSend, owed] = [clock.now(), false];
    forgetOldNote();
    const message = buildMessage({ rider, sent: stamp(), name: by, position: position(), note, meet: roster.meet });
    const carries = noteWaits || meetWaits ? { note: note?.id, meet: roster.meet?.set } : null;
    outgoing = outgoing.then(async () => {
      const sealed = await seal(group.key, encodeMessage(message));
      if (transport.send(sealed) && carries) records = [...records, { id: messageId(sealed), ...carries }].slice(-MAX_RECORDS);
    }).catch(() => { owed = true; });
    if (last - savedLast >= SAVE_EVERY_MS) save();
  }

  function sendAtOnce() {
    if (lastSend !== null && clock.now() - lastSend < APART_MS) owed = true; else send();
  }

  // MARK: Hearing

  const later = (kind) => `Will send when you're back online: ${noteText(kind)}`;

  function changed(state) {
    if (state === "offline") {
      if (noteWaits && records.some((record) => record.note === note.id)) news.say(later(note.kind), clock.now());
      records = [];
    }
    onChange();
  }

  function refused() {
    if (ended) return;
    [ended, isFull, problem] = [true, true, "That group already has 16 riders."];
    outgoing = Promise.resolve(!admitted && store.forgetRide()).then(() => { finished = true; onChange(); });
  }

  function confirmed(id) {
    const index = records.findIndex((record) => record.id === id);
    if (index < 0) return;
    const record = records[index];
    records = records.slice(index + 1);
    if (meetWaits && record.meet === roster.meet?.set) meetWaits = false;
    if (noteWaits && record.note === note.id) {
      noteWaits = false;
      note.provenAt = clock.now();
      news.say(`Sent: ${noteText(note.kind)}`, clock.now());
    }
  }

  function received(frame) {
    if (ended) return;
    if (frame.kind === "message") {
      const heardAt = clock.now();
      incoming = incoming.then(async () => {
        const bytes = await open(group.key, frame.sealed), message = bytes && decodeMessage(bytes, wallNow());
        if (!message || message.rider === rider || ended) return;
        for (const event of roster.receive(message, frame.heldMs, heardAt)) {
          // Somebody else's newer meeting point takes the place of the one that waited.
          if (event.kind === "meet" || event.kind === "meetCleared") meetWaits = false;
          news.handle(event, heardAt);
        }
        onChange();
      }).catch(() => { news.say("Couldn't read a group update.", clock.now()); });
      return;
    }
    if (frame.kind === "got") confirmed(frame.id);
    if (!wasAdmitted) {
      wasAdmitted = true;
      save();
    }
    onChange();
  }

  function tellMeet(at) {
    roster.setMeet(at, by, stamp());
    [meetWaits, waitsSince] = [true, clock.now()];
    sendAtOnce();
    onChange();
  }

  function trouble() {
    if (problem) return problem;
    if (transport.isRefused) return "The relay refused a message. Reload the page.";
    if (transport.losses >= 5) return "Can't reach the relay. It may be over its daily limit. The page keeps trying.";
    return null;
  }

  async function leave(expired = false) {
    if (ended) return;
    const goodbye = transport.state === "online" ? buildMessage({ rider, sent: stamp(), name: by, leaving: true }) : null;
    ended = true;
    const saved = save();
    await outgoing;
    const sealed = goodbye && await seal(group.key, encodeMessage(goodbye)).catch(() => null);
    transport.stop(sealed);
    await saved;
    if (expired) await store.forgetRide();
    finished = true;
    onChange();
  }

  const session = {
    leave,
    // Also when the page is hidden: phones end hidden pages without a word.
    save: () => { if (!ended) return save(); },

    start() {
      save();
      transport.start();
    },

    tick() {
      if (ended) return;
      const now = clock.now();
      if (now >= endsAt) {
        problem = "The group ride ended after 12 hours.";
        outgoing = leave(true);
        return;
      }
      roster.prune(now);
      forgetOldNote();
      transport.tick();
      // Half a tick of slack, or every other tick would be skipped.
      if (owed || lastSend === null || now - lastSend + TICK_MS / 2 > interval()) send();
      onChange();
    },

    // A fix as the browser gives it. One too rough for the group is not used.
    share(next) {
      if (ended || !toPosition(next.coords, next.timestamp, wallNow())) return;
      const isFirst = fix === null;
      fix = next;
      if (isFirst) sendAtOnce();
      onChange();
    },

    stopSharing() {
      if (!fix) return;
      fix = null;
      sendAtOnce();
      onChange();
    },

    // False when it isn't taken: nothing but "all good" takes the place of a call for help that hasn't got out.
    say(kind) {
      if (ended) return false;
      const now = clock.now();
      if (noteWaits && note.kind === "help" && kind !== "help" && kind !== "allGood") {
        news.say(`Still sending: ${noteText("help")}`, now);
        onChange();
        return false;
      }
      forgetOldNote();
      const aboutHelp = kind === "help" || (kind === "allGood" && Boolean(note?.aboutHelp || interrupted));
      interrupted = aboutHelp ? null : note?.aboutHelp ? note : interrupted;
      note = { id: crypto.randomUUID(), kind, aboutHelp, writtenAt: now, provenAt: null };
      [noteWaits, waitsSince] = [true, now];
      news.say(transport.state === "online" ? `Sending: ${noteText(kind)}` : later(kind), now);
      sendAtOnce();
      onChange();
      return true;
    },

    meetHere() {
      const here = position();
      if (ended || !here || here.age >= 25) return false;
      tellMeet(here.at);
      return true;
    },

    callOffMeet() {
      if (!ended) tellMeet(null);
    },

    dismissCalls() {
      news.dismissCalls();
      onChange();
    },

    // The network changed, or the page is in front again. What it sends now has to be confirmed within five seconds.
    wake() {
      if (ended) return;
      transport.wake();
      sendAtOnce();
      session.tick();
    },

    // Everything sealed is sent, and everything heard is read.
    settled: () => Promise.all([outgoing, incoming]),

    view() {
      const now = clock.now(), here = position();
      return {
        state: transport.state, ended: finished, isFull, problem: trouble(), banner: news.banner(now), name: by,
        riders: roster.riders(now), meet: roster.meet?.at ? roster.meet : null, plan: roster.plan,
        hazards: roster.hazards,
        me: here && { at: here.at, speed: here.speed, course: here.course, age: here.age },
        isWaiting: (noteWaits || meetWaits) && (transport.state !== "online" || now - waitsSince > PATIENCE_MS),
      };
    },
  };
  return session;
}
