// Phone Remote relay. Passes sealed messages between one PC and its paired phones.
// It holds no keys, stores nothing and cannot read what it passes on.
import { DurableObject } from 'cloudflare:workers';

const MAX = 70000, PHONES = 4;
const same = (a, b) => {
  const e = new TextEncoder(), x = e.encode(a), y = e.encode(b);
  if (x.length !== y.length) return false;
  let d = 0;
  for (let i = 0; i < x.length; i++) d |= x[i] ^ y[i];
  return d === 0;
};

export default {
  async fetch(req, env) {
    const m = new URL(req.url).pathname.match(/^\/v1\/([0-9a-f]{32})\/(pc|phone)$/);
    if (!same(req.headers.get('Authorization') || '', 'Bearer ' + env.ACCESS)) return new Response('Phone Remote relay', { status: 403 });
    if (!m) return new Response('ok');
    if ((req.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') return new Response('websocket only', { status: 426 });
    return env.RELAY.get(env.RELAY.idFromName(m[1])).fetch(req);
  },
};

export class Relay extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong')); // keeps links open without waking this object
  }

  pc() { return this.ctx.getWebSockets('pc').find(w => w.readyState === WebSocket.OPEN && !w.deserializeAttachment().old); }
  phone(id) { return this.ctx.getWebSockets('p' + id)[0]; }

  fetch(req) {
    const [a, b] = Object.values(new WebSocketPair());
    if (req.url.endsWith('/pc') || new URL(req.url).pathname.endsWith('/pc')) {
      for (const w of this.ctx.getWebSockets('pc')) { w.serializeAttachment({ role: 'pc', old: true }); try { w.close(4001, 'replaced'); } catch {} }
      for (const w of this.ctx.getWebSockets('phone')) try { w.close(4002, 'pc reconnected'); } catch {}
      this.ctx.acceptWebSocket(b, ['pc']);
      b.serializeAttachment({ role: 'pc' });
    } else {
      const pc = this.pc();
      if (!pc) return new Response('pc offline', { status: 404 });
      if (this.ctx.getWebSockets('phone').filter(w => w.readyState === WebSocket.OPEN).length >= PHONES) return new Response('busy', { status: 429 });
      const id = crypto.getRandomValues(new Uint32Array(1))[0];
      this.ctx.acceptWebSocket(b, ['phone', 'p' + id]);
      b.serializeAttachment({ role: 'phone', id });
      pc.send(JSON.stringify({ open: id }));
    }
    return new Response(null, { status: 101, webSocket: a });
  }

  webSocketMessage(ws, data) {
    const me = ws.deserializeAttachment();
    if (typeof data === 'string') {
      if (me.role === 'pc' && !me.old) { let m; try { m = JSON.parse(data); } catch { return; } const p = this.phone(m.close); if (p) try { p.close(1000, 'closed'); } catch {} }
      return;
    }
    if (data.byteLength > MAX) return ws.close(1009, 'too large');
    if (me.role === 'phone') {
      const pc = this.pc();
      if (!pc) return ws.close(4004, 'pc offline');
      const out = new Uint8Array(4 + data.byteLength);
      new DataView(out.buffer).setUint32(0, me.id);
      out.set(new Uint8Array(data), 4);
      pc.send(out);
    } else if (!me.old && data.byteLength > 4) {
      const p = this.phone(new DataView(data).getUint32(0));
      if (p) try { p.send(data.slice(4)); } catch {}
    }
  }

  webSocketClose(ws, code) {
    const me = ws.deserializeAttachment();
    try { ws.close(code === 1005 || code === 1006 ? 1000 : code); } catch {}
    if (me.role === 'phone') { const pc = this.pc(); if (pc) pc.send(JSON.stringify({ close: me.id })); }
    else if (!me.old) for (const w of this.ctx.getWebSockets('phone')) try { w.close(4004, 'pc offline'); } catch {}
  }
  webSocketError(ws) { this.webSocketClose(ws, 1011); }
}
