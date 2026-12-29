import { called } from "./codec.js";
import { noteText } from "./text.js";

const SHOWN_MS = 8_000;
const LINES = {
  joined: (name) => `${name} joined`,
  left: (name) => `${name} left the group`,
  note: (name, note) => `${name}: ${noteText(note)}`,
  meet: (name) => `${name} set a meeting point`,
  meetCleared: (name) => `${name} called off the meeting point`,
  plan: (name) => `${name} shared a route to follow`,
};

// The one banner of the page. A call for help stays until it is taken back or dismissed, and hides everything else.
export function createNews() {
  const calls = new Map();
  let line = null, until = 0;

  function say(text, now) {
    if (calls.size) return;
    [line, until] = [text, now + SHOWN_MS];
  }

  return {
    say,
    handle({ kind, rider, name, note }, now) {
      const text = LINES[kind](called(name), note);
      if (note === "help") {
        calls.set(rider, text);
        line = null;
      } else if (note === "allGood") {
        calls.delete(rider);
      }
      say(text, now);
    },
    dismissCalls() {
      calls.clear();
      line = null;
    },
    banner(now) {
      if (calls.size) return { lines: [...calls.values()], urgent: true };
      return line !== null && now < until ? { lines: [line], urgent: false } : null;
    },
  };
}
