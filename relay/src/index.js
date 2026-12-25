import { DurableObject } from "cloudflare:workers";

const MAX_RIDERS = 16;
const MAX_MESSAGE = 2048;
const MAX_PER_SECOND = 5;
// Phones send at least every 10 seconds.
const SILENT_MS = 30_000;

// Passes sealed messages between the riders of one group. It can't read them, writes
// nothing to storage, and forgets a rider's last message when their connection closes.
export class Room extends DurableObject {
  async fetch() {
    const { 0: client, 1: server } = new WebSocketPair();
    const now = Date.now();
    let others = this.ctx.getWebSockets().filter((other) => other.readyState === WebSocket.OPEN);
    if (others.length >= MAX_RIDERS) {
      // A connection that was lost without a goodbye may still hold the place of the rider who is coming back.
      const silent = others.find((other) => now - (other.deserializeAttachment()?.at ?? now) > SILENT_MS);
      if (!silent) {
        server.accept();
        server.close(4001, "group full");
        return new Response(null, { status: 101, webSocket: client });
      }
      silent.close(4003, "silent");
      others = others.filter((other) => other !== silent);
    }
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ at: now });
    // Clamped: after hibernating elsewhere the clock may be slightly behind.
    for (const other of others) {
      const state = other.deserializeAttachment();
      if (state?.last) server.send(`${Math.max(0, now - state.at)} ${state.last}`);
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(socket, message) {
    if (typeof message !== "string" || message.length > MAX_MESSAGE || !/^[A-Za-z0-9+/=]+$/.test(message)) {
      socket.close(4002, "bad message");
      return;
    }
    const now = Date.now();
    const second = Math.floor(now / 1000);
    const before = socket.deserializeAttachment();
    const count = before?.second === second ? before.count + 1 : 1;
    if (count > MAX_PER_SECOND) return;
    socket.serializeAttachment({ last: message, at: now, second, count });
    for (const other of this.ctx.getWebSockets()) {
      if (other === socket) continue;
      try {
        other.send(`0 ${message}`);
      } catch {
        // That rider's connection is closing; webSocketClose follows.
      }
    }
  }

  webSocketClose(socket) {
    socket.serializeAttachment(null);
    socket.close();
  }

  webSocketError(socket) {
    socket.serializeAttachment(null);
  }
}

// The group's key is after the '#', which browsers never send to a server.
const joinPage = `<!doctype html>
<html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Join a ClusterNav ride</title>
<style>body{font:17px system-ui;margin:0;min-height:100vh;display:grid;place-items:center;text-align:center;background:#0d1424;color:#fff}
main{padding:24px;max-width:22em}a{display:block;margin:24px 0;padding:16px;border-radius:99px;background:#5e94eb;color:#000;font-weight:700;text-decoration:none}</style>
<main><h1>Join the group ride</h1><a id="open">Open ClusterNav</a>
<p>You need the ClusterNav app. It asks before sharing your position.</p></main>
<script>document.getElementById("open").href="n250ride://group"+location.hash</script></html>`;

export default {
  async fetch(request, env) {
    const { pathname } = new URL(request.url);
    if (pathname === "/join") {
      return new Response(joinPage, {
        headers: {
          "content-type": "text/html; charset=utf-8",
          "referrer-policy": "no-referrer",
          "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'",
        },
      });
    }
    const room = pathname.match(/^\/v1\/room\/([0-9a-f]{32})$/)?.[1];
    if (!room) return new Response("Not found", { status: 404 });
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("Expected a WebSocket", { status: 426 });
    }
    return env.ROOMS.getByName(room).fetch(request);
  },
};
