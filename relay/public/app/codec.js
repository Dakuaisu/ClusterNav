// Reads and writes messages as the app does. The wire format is described in docs/protocol/group-ride.md.
// Swift's decoder refuses a wrong type without being asked. Here every check has to be written down.
const VERSION = 1;
const DAY_S = 86_400;
const MAX_NAME = 24;
// One character can be 25 bytes long, and a message has room for only so many.
const MAX_NAME_BYTES = 96;
const MAX_PLACES = 9;
const ROLES = ["lead", "sweep"];
const UUID = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
// Joiners count as control characters too, but emoji and Indian scripts are written with them.
const UNWANTED = /(?![\u200C\u200D])[\p{Cc}\p{Cf}]/gu;

const utf8 = new TextEncoder();
const strictUtf8 = new TextDecoder("utf-8", { fatal: true });
const graphemes = new Intl.Segmenter("en", { granularity: "grapheme" });
const clusters = (text) => [...graphemes.segment(text)].map(({ segment }) => segment);
const byteLength = (text) => utf8.encode(text).length;

// What the relay sends: its own words, or a message and how long it was held. Null for anything else.
export function parseFrame(text) {
  const space = text.indexOf(" ");
  if (space < 1) return null;
  const head = text.slice(0, space), rest = text.slice(space + 1);
  if (head === "relay") return /^\d{1,8}$/.test(rest) ? { kind: "version", version: Number(rest) } : null;
  if (head === "got") return rest.length === 16 ? { kind: "got", id: rest } : null;
  if (!/^\d{1,8}$/.test(head) || Number(head) >= DAY_S * 1_000) return null;
  return { kind: "message", heldMs: Number(head), sealed: rest };
}

function shorten(text, maxBytes) {
  const kept = clusters(text).slice(0, MAX_NAME);
  while (byteLength(kept.join("")) > maxBytes) kept.pop();
  return kept.join("");
}

export function cleanName(text) {
  return shorten(text.replace(UNWANTED, " ").replace(/^[\p{Zs}\t]+|[\p{Zs}\t]+$/gu, ""), MAX_NAME_BYTES);
}

// A plan has room for nine of these only if each is this short. May come out empty.
export function shortLabel(text) {
  return shorten(cleanName(text), MAX_NAME);
}

export const called = (name) => name || "A rider";

// Ends the reading of a message: the app would refuse all of it.
class Refused extends Error {}
const insist = (condition) => { if (!condition) throw new Refused(); };
const isObject = (value) => typeof value === "object" && value !== null && !Array.isArray(value);
const within = (value, low, high) => value >= low && value <= high;
const absent = (value) => value === undefined || value === null;

function number(value) {
  insist(typeof value === "number" && Number.isFinite(value));
  return value;
}

function string(value) {
  insist(typeof value === "string");
  return value;
}

function object(value) {
  insist(isObject(value));
  return value;
}

function whole(value) {
  insist(Number.isInteger(number(value)));
  return value;
}

function uuid(value) {
  insist(UUID.test(string(value)));
  // iPhones write capitals and browsers small letters.
  return value.toLowerCase();
}

function coordinate(latitude, longitude) {
  insist(within(number(latitude), -90, 90) && within(number(longitude), -180, 180));
  return { latitude, longitude };
}

function readPosition(raw) {
  const { at, accuracy, age, speed, course } = object(raw);
  const { latitude, longitude } = object(at);
  const position = { at: coordinate(latitude, longitude), accuracy: number(accuracy), age: number(age) };
  insist(within(accuracy, 0, 10_000) && within(age, 0, DAY_S));
  if (!absent(speed) && within(number(speed), 0, 150)) position.speed = speed;
  if (!absent(course) && number(course) >= 0 && course < 360) position.course = course;
  return position;
}

// The newest meeting point and plan win, so none may come from the far future.
const isNow = (set, wallNowMs) => set > 0 && Number.isSafeInteger(set) && set / 1_000 < wallNowMs / 1_000 + DAY_S;

function readMeet(raw, wallNowMs) {
  const { at, by, set } = object(raw);
  const meet = { at: null, by: cleanName(string(by)), set: whole(set) };
  if (!absent(at)) meet.at = coordinate(object(at).latitude, at.longitude);
  return isNow(set, wallNowMs) ? meet : null;
}

// Half away from zero, as Swift rounds.
const rounded = (value, scale) => (Math.sign(value) * Math.round(Math.abs(value) * scale)) / scale;

function readPlan(raw, wallNowMs) {
  const { places, by, set } = object(raw);
  insist(Array.isArray(places));
  const plan = {
    places: places.map((place) => {
      const { a, o, l } = object(place);
      const { latitude, longitude } = coordinate(a, o);
      return { at: { latitude: rounded(latitude, 1e5), longitude: rounded(longitude, 1e5) }, label: shortLabel(string(l)) };
    }),
    by: cleanName(string(by)),
    set: whole(set),
  };
  return places.length > 0 && places.length <= MAX_PLACES && isNow(set, wallNowMs) ? plan : null;
}

function readHazards(items) {
  const pins = [];
  for (const item of items) {
    try {
      const { id, kind, at, age } = object(item);
      if (!["pothole", "gravel", "water", "police", "roadblock"].includes(kind) || number(age) < 0) continue;
      pins.push({ id: uuid(id), kind, age, at: coordinate(object(at).latitude, at.longitude) });
      if (pins.length === 4) break;
    } catch (error) { if (!(error instanceof Refused)) throw error; }
  }
  return pins;
}

function readMessage(raw, wallNowMs) {
  const { v, rider, sent, name, position, note, meet, role, plan, leaving } = object(raw);
  insist(v === VERSION);
  insist(whole(sent) > 0 && Number.isSafeInteger(sent));
  const message = { rider: uuid(rider), sent, name: cleanName(string(name)) };
  if (!absent(position)) message.position = readPosition(position);
  if (!absent(note)) message.note = { id: uuid(object(note).id), kind: string(note.kind) };
  if (!absent(meet)) message.meet = readMeet(meet, wallNowMs) ?? undefined;
  if (!absent(role) && ROLES.includes(string(role))) message.role = role;
  if (!absent(plan)) message.plan = readPlan(plan, wallNowMs) ?? undefined;
  if (Array.isArray(raw.hazards)) message.hazards = readHazards(raw.hazards);
  if (!absent(leaving)) {
    insist(typeof leaving === "boolean");
    message.leaving = leaving;
  }
  for (const key of ["meet", "plan"]) if (message[key] === undefined) delete message[key];
  return message;
}

// Null for whatever an iPhone would drop as well.
export function decodeMessage(bytes, wallNowMs) {
  try {
    return readMessage(JSON.parse(strictUtf8.decode(bytes)), wallNowMs);
  } catch {
    return null;
  }
}

// What the page knows, as a message. Keys that don't apply are left out. It never writes a role or a plan.
export function buildMessage({ rider, sent, name, position, note, meet, leaving }) {
  const message = { v: VERSION, rider, sent, name: cleanName(name) };
  if (leaving) return { ...message, leaving: true };
  if (position) message.position = position;
  if (note) message.note = { id: note.id, kind: note.kind };
  if (meet) message.meet = { ...(meet.at && { at: meet.at }), by: meet.by, set: meet.set };
  return message;
}

export function encodeMessage(message) {
  return utf8.encode(JSON.stringify(message));
}

// A browser's fix as iPhones accept it, or null. One number out of range would make them drop the whole message.
export function toPosition(coords, fixTimeMs, wallNowMs) {
  const { latitude, longitude, accuracy, speed, heading } = coords;
  if (![latitude, longitude, accuracy].every(Number.isFinite)) return null;
  if (!within(latitude, -90, 90) || !within(longitude, -180, 180) || !within(accuracy, 0, 10_000)) return null;
  const age = (wallNowMs - fixTimeMs) / 1_000;
  const position = {
    at: { latitude: rounded(latitude, 1e6), longitude: rounded(longitude, 1e6) },
    accuracy: rounded(accuracy, 10),
    age: Number.isFinite(age) ? rounded(Math.min(Math.max(age, 0), DAY_S), 10) : 0,
  };
  if (Number.isFinite(speed) && within(speed, 0, 150)) position.speed = rounded(speed, 10);
  const course = Number.isFinite(heading) ? rounded(heading, 10) : -1;
  if (course >= 0 && course < 360) position.course = course;
  return position;
}
