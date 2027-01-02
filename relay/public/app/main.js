import { createClock } from "./clock.js";
import { cleanName } from "./codec.js";
import { deriveGroup } from "./crypto.js";
import { appLink, findInvite, inviteLink, secretBytes, takeFragment } from "./invite.js";
import { looksEmbedded, missing, platform, TOO_OLD } from "./platform.js";
import { watch } from "./position.js";
import { createSession, TICK_MS } from "./session.js";
import { createStore, holdRide, indexedDbBackend, mapAllowed, memoryBackend, rideFor, works } from "./store.js";
import { createTransport } from "./transport.js";
import { createUi, noteTapped } from "./ui.js";
import { createWakeLock } from "./wakelock.js";

// The only place the invitation is kept. Never in storage, the title, an error or the address.
let secret = takeFragment(location, history);
const INCOMPLETE = "This invitation is incomplete. Ask your friend to send it again.";
const clock = createClock(), ui = createUi(document, {
  onRider: (id) => map?.centre(id),
  onNote: (kind) => noteTapped(kind, { confirm: ui.confirm, say: (note) => session?.say(note), isSharing: Boolean(session?.view().me) }),
});
let store, isKept = true, stored = null, group = null, session = null, release = null, ticker = null;
// A second invitation, opened during a ride.
let second = null;
let isJoining = false, isBlocked = false;
// `mapTry` counts, so that a map that arrives late is not shown after all.
let prefs = {}, map = null, mapTry = 0, hasFailed = false;
// Following the phone's position, only from a tap on the button until it is stopped. A reload never starts it again.
let watcher = null, shareProblem = "";
const screenLock = createWakeLock({ wakeLock: navigator.wakeLock, document, onChange: render });

const isVisible = () => document.visibilityState === "visible";

function render() {
  if (!session) return;
  const view = session.view();
  if (view.ended) return ended(view);
  // The browser knows before the relay's silence does.
  if (!navigator.onLine) view.state = "offline";
  const mapState = prefs.map === undefined ? "ask" : !mapAllowed(prefs) ? "off" : hasFailed ? "failed" : "on";
  ui.showRide(view, { canInvite: Boolean(secret), isKept, map, mapState, isSharing: Boolean(watcher), shareProblem, awake: screenLock.state });
}

function share() {
  if (watcher || !session) return;
  shareProblem = "";
  watcher = watch({
    geolocation: navigator.geolocation, timers: globalThis, now: clock.now, isVisible,
    onFix: (fix) => session?.share(fix),
    onProblem(problem) {
      shareProblem = problem?.text ?? "";
      if (problem?.isOver) stopSharing(shareProblem); else render();
    },
  });
  if (watcher) screenLock.want(ui.find("awake").checked);
  render();
}

function stopSharing(text) {
  watcher?.stop();
  [watcher, shareProblem] = [null, text];
  screenLock.want(false);
  session?.stopSharing();
  render();
}

function closeMap() {
  mapTry += 1;
  map?.remove();
  [map, hasFailed] = [null, false];
  ui.find("map").hidden = true;
}

// The list and the sketch never wait for it.
async function showMap() {
  closeMap();
  const own = mapTry, container = ui.find("map");
  container.classList.add("opening");
  container.hidden = false;
  let opened = null;
  try {
    const { openMap } = await import("./map.js");
    if (own === mapTry) opened = await openMap(container);
  } catch { /* As if it hadn't loaded. */ }
  if (own !== mapTry) return opened?.remove();
  [map, hasFailed] = [opened, !opened];
  container.hidden = !opened;
  // Not the whole list: the map has put a class of its own there.
  container.classList.remove("opening");
  render();
}

async function answerMap(answer) {
  prefs = { map: answer };
  await store.savePrefs(prefs);
  if (mapAllowed(prefs)) showMap(); else closeMap();
  render();
}

async function ended({ problem, isFull }) {
  ui.clearLinks();
  clearInterval(ticker);
  release?.();
  [session, release] = [null, null];
  closeMap();
  stopSharing("");
  if (isBlocked) return;
  stored = await store.loadRide(Date.now());
  if (second) return invited(second);
  // A place may come free. After any other end the way back is the ride that was kept, or the invitation again.
  if (!isFull) group = null;
  if (!isFull && !stored) secret = null;
  showOutside(problem ?? "You left the group.");
}

function showOutside(notice) {
  ui.clearLinks();
  ui.setText("notice", notice);
  ui.setText("paste-problem", "");
  ui.find("other-relay").hidden = true;
  ui.find("back").hidden = !stored && !group;
  ui.find("forget").hidden = !stored;
  ui.setText("rejoin", stored ? `Rejoin your last ride as ${stored.name}` : "Try again");
  ui.show("outside");
}

async function invited(found) {
  ui.clearLinks();
  [secret, second] = [found, null];
  group = await deriveGroup(secretBytes(secret));
  const kind = platform(navigator.userAgent, navigator.maxTouchPoints);
  ui.find("app-first").hidden = kind !== "apple";
  ui.find("app-last").hidden = kind !== "other";
  for (const id of ["open-first", "open-last"]) ui.find(id).href = appLink(location.host, secret);
  ui.find("embedded").hidden = !looksEmbedded(navigator.userAgent);
  if (stored?.room === group.room && !ui.find("name").value) ui.find("name").value = stored.name;
  checkName();
  ui.setText("join-problem", "");
  ui.show("invitation");
}

function checkName() {
  ui.find("join").disabled = !cleanName(ui.find("name").value);
}

async function join(name) {
  if (session || isJoining) return;
  isJoining = true;
  release = await holdRide(navigator.locks);
  isJoining = false;
  if (!release) return tell("This ride is already open in another tab.");
  const ride = rideFor(stored, group, name, Date.now());
  const url = `${location.protocol === "https:" ? "wss://" : "ws://"}${location.host}/v1/room/${group.room}`;
  session = createSession({
    ...ride, group, clock, wallNow: Date.now, store, onChange: render,
    connect: (on) => createTransport({
      url, now: clock.now, timers: globalThis, WebSocketImpl: WebSocket, isVisible, on,
    }),
  });
  ticker = setInterval(session.tick, TICK_MS);
  ui.find("second").hidden = true;
  ui.show("ride");
  session.start();
  if (mapAllowed(prefs)) showMap();
  render();
}

function tell(problem) {
  ui.setText(ui.find("invitation").hidden ? "notice" : "join-problem", problem);
}

async function opened(found) {
  const { room } = await deriveGroup(secretBytes(found));
  if (!session) return invited(found);
  if (room === group.room) secret = found; else second = found;
  ui.find("second").hidden = !second;
  render();
}

function pasted(text) {
  ui.clearLinks();
  const found = findInvite(text, location.host), isElsewhere = found?.relay && found.relay !== location.host.toLowerCase();
  ui.find("other-relay").hidden = !isElsewhere;
  ui.setText("paste-problem", found ? (found.kind === "incomplete" ? INCOMPLETE : "") : "That isn't a group ride link.");
  if (found?.kind !== "invitation") return;
  if (!isElsewhere) return invited(found.secret);
  // Joining here would lead to an empty room.
  ui.setText("other-relay-text", `This invitation is for another relay (${found.relay}).`);
  ui.find("other-relay-link").href = inviteLink(found.relay, found.secret);
}

function listen() {
  const on = (id, event, run) => ui.find(id).addEventListener(event, (happened) => { happened.preventDefault(); run(happened); });
  ui.find("name").addEventListener("input", checkName);
  on("join-form", "submit", () => { const name = cleanName(ui.find("name").value); if (name) join(name); });
  on("paste-form", "submit", () => pasted(ui.find("paste").value));
  on("rejoin", "click", () => {
    if (stored) group = { room: stored.room, key: stored.key };
    join(stored?.name ?? cleanName(ui.find("name").value));
  });
  on("forget", "click", async () => {
    await store.forgetRide();
    [stored, group] = [null, null];
    showOutside("");
  });
  on("share", "click", share);
  on("share-stop", "click", () => stopSharing("Stopped. Friends see where you were last, marked as old."));
  ui.find("awake").addEventListener("change", () => { screenLock.want(ui.find("awake").checked); render(); });
  on("everyone", "click", () => map?.fitAll());
  on("map-yes", "click", () => answerMap("yes"));
  on("map-no", "click", () => answerMap("no"));
  on("map-switch", "click", () => answerMap(mapAllowed(prefs) ? "no" : "yes"));
  on("dismiss", "click", () => session?.dismissCalls());
  on("meet-here", "click", () => session?.meetHere());
  on("meet-off", "click", () => session?.callOffMeet());
  on("leave", "click", () => session?.leave());
  on("switch", "click", () => session?.leave());
  on("stay", "click", () => { second = null; ui.find("second").hidden = true; });
  on("copy", "click", () => ui.copy(ui.find("copy"), ui.find("copy-link"), inviteLink(location.host, secret)));
  on("embedded-copy", "click", () => ui.copy(ui.find("embedded-copy"), ui.find("embedded-link"), inviteLink(location.host, secret)));
  addEventListener("hashchange", () => {
    const found = takeFragment(location, history);
    if (found) opened(found); else if (found === null && !session) showOutside(INCOMPLETE);
  });
  addEventListener("resize", ui.redraw);
  addEventListener("offline", render);
  addEventListener("online", () => {
    session?.wake();
    if (session && hasFailed && mapAllowed(prefs)) showMap();
  });
  addEventListener("pagehide", () => session?.save());
  document.addEventListener("visibilitychange", () => {
    clock.now();
    if (!isVisible()) return session?.save();
    session?.wake();
    watcher?.refresh();
  });
  // Older browsers don't count the page's own relay as its own.
  document.addEventListener("securitypolicyviolation", ({ effectiveDirective, blockedURI }) => {
    if (effectiveDirective !== "connect-src" || !/^wss?/.test(blockedURI)) return;
    isBlocked = true;
    session?.leave();
    ui.stop("This browser blocks the connection to the relay. Update it, or open the link in another browser.");
  });
}

async function start() {
  if (missing(globalThis).length) return ui.stop(TOO_OLD);
  const backend = indexedDbBackend();
  isKept = await works(backend);
  store = createStore(isKept ? backend : memoryBackend());
  stored = await store.loadRide(Date.now());
  prefs = await store.loadPrefs();
  listen();
  if (secret) return invited(secret);
  // A reload has no fragment either, and isn't an invitation that lost its end.
  showOutside(secret === undefined && stored ? "" : INCOMPLETE);
}

start();
// Only makes a later visit start sooner. Without it everything works.
navigator.serviceWorker?.register("/sw.js", { updateViaCache: "none" }).catch(() => {});
