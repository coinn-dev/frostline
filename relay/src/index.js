// A mailbox and a live line per group for small, already-encrypted Frostline packets. It never sees names,
// positions, voices or the group code. Messages are deleted after 3 hours; voice is passed on and never stored.
import { DurableObject } from "cloudflare:workers";

const LIFE_MS = 3 * 3600_000, MAX_FRAME = 200, MAX_BATCH = 16, MAX_KEPT = 300, MAX_REPLY = 4096, PER_MINUTE = 60;
const MAX_ONLINE = 32, MAX_VOICE = 2000, MAX_LIVE = 300, STORE_PER_MINUTE = 40, LIVE_PER_SECOND = 15, LIVE_AT_ONCE = 60;

// Live line, first byte.  From a device: 1 keep this, 2 voice for these devices, 3 position, 7 help.
// To a device: 1 a kept message with its number, 2 voice, 3 position or help, 4 you have everything up to here, 5 kept, 6 who is online.
const numbered = (kind, n, frame) => {
  const b = new Uint8Array(5 + (frame ? frame.length : 0));
  b[0] = kind;
  new DataView(b.buffer).setInt32(1, n);
  if (frame) b.set(frame, 5);
  return b;
};
const post = (ws, b) => { try { ws.send(b); } catch { /* closing */ } };

export class Group extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    ctx.storage.sql.exec("CREATE TABLE IF NOT EXISTS m (n INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, who TEXT NOT NULL, frame BLOB NOT NULL UNIQUE)");
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("p", "o")); // keeps a phone line open without waking this object
  }

  minute = 0;
  count = 0;
  pace = new Map(); // per device: messages kept this minute, live packets this second

  // null means this group is asking too often. after: last number this device has. -1 means "new here": it gets recent messages.
  async swap(who, after, frames) {
    const sql = this.ctx.storage.sql, now = Date.now(), minute = Math.floor(now / 60_000);
    if (minute !== this.minute) { this.minute = minute; this.count = 0; }
    if (++this.count > PER_MINUTE) return null;
    sql.exec("DELETE FROM m WHERE at < ?", now - LIFE_MS);
    for (const f of frames) this.keep(who, f, now);
    if (frames.length) await this.tidyLater(now);
    const out = [];
    let last = after, size = 0;
    for (const r of sql.exec("SELECT n, who, frame FROM m WHERE n > ? ORDER BY n", after)) {
      const f = new Uint8Array(r.frame);
      if (r.who !== who) {
        if (size + f.length + 1 > MAX_REPLY) break; // the rest comes next time
        out.push(f);
        size += f.length + 1;
      }
      last = r.n;
    }
    return { last, out };
  }

  // Stores a message once and hands it to everybody online. Returns its number.
  keep(who, frame, now) {
    const sql = this.ctx.storage.sql;
    const added = sql.exec("INSERT OR IGNORE INTO m (at, who, frame) VALUES (?, ?, ?) RETURNING n", now, who, frame).toArray();
    if (!added.length) return sql.exec("SELECT n FROM m WHERE frame = ?", frame).one().n;
    const n = added[0].n;
    sql.exec("DELETE FROM m WHERE n <= ?", n - MAX_KEPT);
    const b = numbered(1, n, frame);
    for (const ws of this.ctx.getWebSockets()) if (ws.deserializeAttachment()?.who !== who) post(ws, b);
    return n;
  }

  async tidyLater(now) { if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(now + LIFE_MS); }

  // GET /<tag>/live/<device hex>/<after>/<1 if it wants voice>
  async fetch(req) {
    const [, , , who, after, voice] = new URL(req.url).pathname.split("/");
    for (const old of this.ctx.getWebSockets(who)) { old.serializeAttachment(null); try { old.close(4000, "newer line"); } catch { /* gone */ } }
    if (this.online().length >= MAX_ONLINE) return new Response(null, { status: 503 });
    const { 0: client, 1: server } = new WebSocketPair();
    this.ctx.acceptWebSocket(server, [who]);
    server.serializeAttachment({ who, voice: voice === "1" });
    const sql = this.ctx.storage.sql;
    sql.exec("DELETE FROM m WHERE at < ?", Date.now() - LIFE_MS);
    let last = Number(after);
    for (const r of sql.exec("SELECT n, who, frame FROM m WHERE n > ? ORDER BY n", last)) {
      if (r.who !== who) post(server, numbered(1, r.n, new Uint8Array(r.frame)));
      last = r.n;
    }
    post(server, numbered(4, last));
    this.tellWho();
    return new Response(null, { status: 101, webSocket: client });
  }

  online(except) { return this.ctx.getWebSockets().filter((w) => w !== except && w.deserializeAttachment()); }

  tellWho(except) {
    const all = this.online(except), b = new Uint8Array(1 + all.length * 5), v = new DataView(b.buffer);
    b[0] = 6;
    all.forEach((w, i) => {
      const a = w.deserializeAttachment();
      v.setUint32(1 + i * 5, parseInt(a.who, 16));
      b[5 + i * 5] = a.voice ? 1 : 0;
    });
    for (const w of all) post(w, b);
  }

  allowed(who, live) {
    const now = Date.now(), p = this.pace.get(who) || { minute: 0, kept: 0, tokens: LIVE_AT_ONCE, at: now };
    this.pace.set(who, p);
    if (live) {
      p.tokens = Math.min(LIVE_AT_ONCE, p.tokens + (now - p.at) / 1000 * LIVE_PER_SECOND);
      p.at = now;
      return p.tokens >= 1 && p.tokens-- >= 1;
    }
    const minute = Math.floor(now / 60_000);
    if (minute !== p.minute) { p.minute = minute; p.kept = 0; }
    return ++p.kept <= STORE_PER_MINUTE;
  }

  async webSocketMessage(ws, msg) {
    const me = ws.deserializeAttachment();
    if (!me || typeof msg === "string") return;
    const b = new Uint8Array(msg), kind = b[0];
    if (kind === 1) {
      if (b.length < 2 || b.length > 1 + MAX_FRAME || !this.allowed(me.who, false)) return;
      const now = Date.now();
      post(ws, numbered(5, this.keep(me.who, b.slice(1), now)));
      await this.tidyLater(now);
      return;
    }
    if (!this.allowed(me.who, true)) return;
    if (kind === 2) { // [2][count][device]...[voice]: only those out of Bluetooth range pay for it
      const n = b[1], from = 2 + n * 4;
      if (!n || b.length <= from || b.length > from + MAX_VOICE) return;
      const v = new DataView(b.buffer), to = new Set();
      for (let i = 0; i < n; i++) to.add(v.getUint32(2 + i * 4).toString(16));
      const out = b.slice(from - 1);
      out[0] = 2;
      for (const w of this.online(ws)) { const a = w.deserializeAttachment(); if (a.voice && to.has(a.who)) post(w, out); }
    } else if ((kind === 3 || kind === 7) && b.length > 1 && b.length <= MAX_LIVE) {
      const out = b.slice();
      out[0] = 3;
      for (const w of this.online(ws)) if (kind === 7 || w.deserializeAttachment().voice) post(w, out);
    }
  }

  async webSocketClose(ws) { this.gone(ws); }
  async webSocketError(ws) { this.gone(ws); }
  gone(ws) {
    const me = ws.deserializeAttachment();
    if (!me) return; // replaced by a newer line
    this.pace.delete(me.who);
    this.tellWho(ws);
  }

  // Rows go, the counter stays, so devices never miss messages after a quiet spell.
  async alarm() {
    const sql = this.ctx.storage.sql;
    sql.exec("DELETE FROM m WHERE at <= ?", Date.now() - LIFE_MS);
    const next = sql.exec("SELECT MIN(at) AS at FROM m").one().at;
    if (next !== null) await this.ctx.storage.setAlarm(next + LIFE_MS);
  }
}

// POST /<64 hex group tag>  body: device(4) after(4) then [length(1) frame]...   reply: last(4) then [length(1) frame]...
export default {
  async fetch(req, env) {
    const path = new URL(req.url).pathname, tag = path.slice(1, 65);
    const live = req.method === "GET" && /^\/[0-9a-f]{64}\/live\/[0-9a-f]{1,8}\/-?\d{1,9}\/[01]$/.test(path);
    if (!live && (req.method !== "POST" || !/^\/[0-9a-f]{64}$/.test(path))) return new Response(null, { status: 404 });
    const { success } = await env.LIMIT.limit({ key: req.headers.get("cf-connecting-ip") || "none" });
    if (!success) return new Response(null, { status: 429 });
    if (live) return req.headers.get("upgrade")?.toLowerCase() === "websocket" ? env.GROUP.getByName(tag).fetch(req) : new Response(null, { status: 426 });
    if (Number(req.headers.get("content-length") || 0) > 8 + MAX_BATCH * (MAX_FRAME + 1)) return new Response(null, { status: 413 });
    const b = new Uint8Array(await req.arrayBuffer());
    if (b.length < 8 || b.length > 8 + MAX_BATCH * (MAX_FRAME + 1)) return new Response(null, { status: 400 });
    const v = new DataView(b.buffer), frames = [];
    for (let i = 8; i < b.length; ) {
      const n = b[i++];
      if (!n || n > MAX_FRAME || i + n > b.length || frames.length === MAX_BATCH) return new Response(null, { status: 400 });
      frames.push(b.slice(i, i + n));
      i += n;
    }
    const reply = await env.GROUP.getByName(tag).swap(v.getUint32(0).toString(16), v.getInt32(4), frames);
    if (!reply) return new Response(null, { status: 429 });
    const { last, out } = reply;
    const r = new Uint8Array(4 + out.reduce((s, f) => s + 1 + f.length, 0));
    new DataView(r.buffer).setInt32(0, last);
    let i = 4;
    for (const f of out) { r[i++] = f.length; r.set(f, i); i += f.length; }
    return new Response(r, { headers: { "content-type": "application/octet-stream", "cache-control": "no-store" } });
  },
};
