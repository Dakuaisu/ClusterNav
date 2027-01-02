import { DurableObject } from "cloudflare:workers";

// Told to every phone that connects. A relay that says nothing is version 1, which neither confirms nor keeps.
const VERSION = 2;
const MAX_RIDERS = 16;
const MAX_MESSAGE = 2048;
const MAX_PER_SECOND = 5;
// Phones send at least every 10 seconds.
const SILENT_MS = 30_000;
// Phones forget a rider they haven't heard for that long.
const FORGET_MS = 3_600_000;
// Base64 of a nonce, a tag and whatever is between them.
const SEALED = /^(?:[A-Za-z0-9+/]{4}){9,}(?:[A-Za-z0-9+/]{4}|[A-Za-z0-9+/]{3}=|[A-Za-z0-9+/]{2}==)$/;

function send(socket, text) {
  try {
    socket.send(text);
  } catch {
    // That connection is closing; webSocketClose follows.
  }
}

// Forgets the rider's messages too.
function close(socket, code, reason) {
  try {
    socket.serializeAttachment(null);
    socket.close(code, reason);
  } catch {
    // It has closed already.
  }
}

// Passes sealed messages between the riders of one group. It can't read them, writes
// nothing to storage, and forgets a rider's messages when their connection closes.
export class Room extends DurableObject {
  async fetch() {
    const { 0: client, 1: server } = new WebSocketPair();
    const now = Date.now();
    let others = this.ctx.getWebSockets().filter((other) => other.readyState === WebSocket.OPEN);
    if (others.length >= MAX_RIDERS) {
      // A connection that was lost without a goodbye may still hold the place of the rider who is coming back.
      const heard = (other) => other.deserializeAttachment()?.at ?? 0;
      const quietest = others.reduce((a, b) => (heard(b) < heard(a) ? b : a));
      if (now - heard(quietest) <= SILENT_MS) {
        server.accept();
        server.close(4001, "group full");
        return new Response(null, { status: 101, webSocket: client });
      }
      close(quietest, 4003, "silent");
      others = others.filter((other) => other !== quietest);
    }
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ at: now });
    send(server, `relay ${VERSION}`);
    for (const other of others) {
      const { kept, keptAt, last, at } = other.deserializeAttachment() ?? {};
      for (const [message, since] of [[kept, keptAt], [last, at]]) {
        // Clamped: after hibernating elsewhere the clock may be slightly behind.
        const held = Math.max(0, now - since);
        if (message && held < FORGET_MS) send(server, `${held} ${message}`);
      }
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(socket, data) {
    if (typeof data !== "string" || data.length > MAX_MESSAGE + 5) return close(socket, 4002, "bad message");
    const keep = data.startsWith("keep ");
    const message = keep ? data.slice("keep ".length) : data;
    if (message.length > MAX_MESSAGE || !SEALED.test(message)) {
      return close(socket, 4002, "bad message");
    }
    const now = Date.now();
    const before = socket.deserializeAttachment() ?? {};
    let second = Math.floor(now / 1000);
    // The clock may step back slightly, which must not start another allowance.
    if (second + 1 === before.second) second = before.second;
    const count = before.second === second ? before.count + 1 : 1;
    // Nor is it confirmed, so the phone sends it again.
    if (count > MAX_PER_SECOND) {
      if (before.flood === second) return;
      const floods = before.flood === second - 1 ? before.floods + 1 : 1;
      // A single burst can touch two seconds, but not three.
      if (floods > 2) return close(socket, 1008, "rate limit");
      socket.serializeAttachment({ ...before, flood: second, floods });
      return;
    }
    const messages = keep ? { kept: message, keptAt: now } : { kept: before.kept, keptAt: before.keptAt, last: message };
    socket.serializeAttachment({ at: now, second, count, flood: before.flood, floods: before.floods, ...messages });
    for (const other of this.ctx.getWebSockets()) {
      if (other !== socket) send(other, `0 ${message}`);
    }
    send(socket, `got ${message.slice(0, 16)}`);
  }

  webSocketClose(socket) {
    close(socket);
  }

  webSocketError(socket) {
    close(socket, 1011, "error");
  }
}

export default {
  async fetch(request, env) {
    const { pathname, origin } = new URL(request.url);
    const room = pathname.match(/^\/v1\/room\/([0-9a-f]{32})$/)?.[1];
    if (!room) return new Response("Not found", { status: 404 });
    if (request.method !== "GET") {
      return new Response("Method not allowed", { status: 405, headers: { allow: "GET" } });
    }
    const source = request.headers.get("Origin");
    if (source !== null && source !== origin) return new Response("Forbidden", { status: 403 });
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("Expected a WebSocket", { status: 426 });
    }
    return env.ROOMS.getByName(room).fetch(request);
  },
};
