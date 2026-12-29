import { called } from "./codec.js";
import { formatDistance } from "./geo.js";

const LIVE_MS = 25_000;
const NEAR_M = 50;
const ROLES = { lead: "Lead", sweep: "Sweep" };
// On the button, and after the rider's name.
const NOTES = {
  fuel: ["Fuel stop", "stopping for fuel"],
  wait: ["Wait for me", "wait for me"],
  pullOver: ["Pulling over", "pulling over"],
  goOn: ["Go on without me", "go on without me"],
  allGood: ["All good", "all good"],
  help: ["Need help", "needs help"],
};

export const NOTE_KINDS = Object.keys(NOTES);
export const noteLabel = (kind) => NOTES[kind]?.[0];
export const noteText = (kind) => NOTES[kind]?.[1];

// "Ravi · Lead"
export function titled({ name, role }) {
  return called(name) + (role ? ` · ${ROLES[role]}` : "");
}

function ago(ms) {
  const seconds = Math.floor(ms / 1_000);
  return seconds < 60 ? `${seconds} s` : `${Math.floor(seconds / 60)} min`;
}

// `gap` is where they are from here, if that is known.
export function detail(rider, gap) {
  if (!rider.position) return rider.quiet > LIVE_MS ? `Not heard for ${ago(rider.quiet)}` : "No position yet";
  if (rider.stale) return `Seen ${ago(rider.age)} ago`;
  const parts = [];
  if (gap) {
    const far = formatDistance(gap.metres);
    parts.push(gap.side ? `${far} ${gap.side}` : gap.metres < NEAR_M ? "With you" : `${far} away`);
  }
  if (rider.stopped) parts.push(`stopped ${Math.floor(rider.stoppedFor / 60_000)} min`);
  return parts.length ? parts.join(" · ") : "On the map";
}
