import { parseFrame } from "./codec.js";
import { messageId } from "./crypto.js";

const FULL = 4001;
const REFUSED = 4002;
const SILENCE_MS = 25_000;
const CONNECT_MS = 12_000;
const PROBE_MS = 5_000;
const LONGEST_WAIT_S = 30;

// One connection to the relay, made again whenever it is lost. A browser can't ping, so only the relay's confirmations
// tell a dead connection from a quiet group. `now` is the page's own clock, see clock.js.
export function createTransport({ url, now, timers, WebSocketImpl, isVisible, on }) {
  let state = "offline", socket = null, retry = null, startedAt = 0;
  let losses = 0, refusals = 0, admitted = false;
  // Sent and not confirmed yet, oldest first.
  let pending = [];
  // The network may have changed. The relay has until then to confirm something sent since.
  let probe = null;

  function change(next) {
    if (state === next) return;
    state = next;
    on.state(state);
  }

  // Its later events are nobody's business any more.
  function letGo() {
    const old = socket;
    if (old) old.onopen = old.onmessage = old.onclose = old.onerror = null;
    timers.clearTimeout(retry);
    [socket, pending, probe, retry] = [null, [], null, null];
    return old;
  }

  function drop() {
    letGo()?.close();
  }

  function connect() {
    drop();
    // A page nobody looks at must not take a place from a rider.
    if (!isVisible()) return change("offline");
    startedAt = now();
    const current = new WebSocketImpl(url);
    socket = current;
    current.onopen = () => { change("online"); on.open(); };
    current.onmessage = ({ data }) => received(data);
    current.onclose = ({ code }) => lost(code);
    change("connecting");
  }

  function lost(code) {
    drop();
    // Somebody already in keeps trying: their own lost connection can still hold their place.
    if (code === FULL && !admitted) {
      change("stopped");
      return on.full();
    }
    if (code === REFUSED) refusals += 1;
    const wait = Math.min(2 ** Math.min(losses, 5), LONGEST_WAIT_S);
    losses += 1;
    retry = timers.setTimeout(connect, wait * 1_000);
    change("offline");
  }

  function received(data) {
    const frame = typeof data === "string" ? parseFrame(data) : null;
    if (!frame) return;
    if (frame.kind !== "message") [losses, admitted] = [0, true];
    if (frame.kind === "got") {
      const index = pending.findIndex(({ id }) => id === frame.id);
      // The ones before it were dropped by a busy relay.
      if (index >= 0) pending = pending.slice(index + 1);
      if (probe?.id && !pending.some(({ id }) => id === probe.id)) probe = null;
      refusals = 0;
    }
    on.frame(frame);
  }

  return {
    get state() { return state; },
    // In a row, without a word from the relay.
    get losses() { return losses; },
    get isRefused() { return refusals >= 2; },
    // The relay has let this page in since it was opened.
    get isAdmitted() { return admitted; },
    start: connect,

    send(text) {
      if (state !== "online") return false;
      const id = messageId(text);
      pending.push({ id, at: now() });
      if (probe) probe.id ??= id;
      socket.send(text);
      return true;
    },

    tick() {
      const since = now();
      if (state === "connecting" && since - startedAt > CONNECT_MS) return lost();
      if (state !== "online") return;
      if (probe && since > probe.until) {
        losses = 0;
        return lost();
      }
      if (pending.length && since - pending[0].at > SILENCE_MS) lost();
    },

    // The network changed or the page is in front again. An old connection can look fine while nothing gets through.
    wake() {
      if (state === "stopped") return;
      if (state === "online") {
        // The phone may have slept, and the answers be waiting to be read.
        const since = now();
        pending.forEach((message) => { message.at = since; });
        probe ??= { until: since + PROBE_MS, id: null };
        return;
      }
      losses = 0;
      connect();
    },

    stop(goodbye) {
      const wasOnline = state === "online", last = letGo();
      state = "stopped";
      if (wasOnline && goodbye) {
        try { last.send(goodbye); } catch { /* The connection has already gone. */ }
      }
      last?.close(1000);
    },
  };
}
