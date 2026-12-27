// node test/live.mjs [http://localhost:8787]   Checks the mailbox and the live line against a running relay.
import assert from "node:assert";
import { randomBytes } from "node:crypto";
const base = process.argv[2] || "http://localhost:8787", tag = randomBytes(32).toString("hex"), wait = (ms) => new Promise((r) => setTimeout(r, ms));
const frame = (n = 60) => new Uint8Array(randomBytes(n)), hex = (b) => Buffer.from(b).toString("hex");
async function line(id, after = -1, voice = 1) {
  const ws = new WebSocket(`${base.replace("http", "ws")}/${tag}/live/${id.toString(16)}/${after}/${voice}`), got = [];
  ws.binaryType = "arraybuffer";
  ws.onmessage = (e) => got.push(typeof e.data === "string" ? e.data : new Uint8Array(e.data));
  await new Promise((ok, no) => { ws.onopen = ok; ws.onerror = no; });
  await wait(150);
  const l = { ws, got, of: (k) => got.filter((g) => g[0] === k && typeof g !== "string"), send: (...p) => ws.send(Buffer.concat(p.map((x) => Buffer.from(x)))), closed: false };
  ws.onclose = () => { l.closed = true; };
  return l;
}
async function swap(id, after, ...frames) {
  const h = Buffer.alloc(8); h.writeUInt32BE(id); h.writeInt32BE(after, 4);
  const r = await fetch(`${base}/${tag}`, { method: "POST", body: Buffer.concat([h, ...frames.flatMap((f) => [Buffer.from([f.length]), Buffer.from(f)])]) });
  assert.equal(r.status, 200);
  const b = Buffer.from(await r.arrayBuffer()), out = [];
  for (let i = 4; i < b.length; i += b[i] + 1) out.push(hex(b.subarray(i + 1, i + 1 + b[i])));
  return { last: b.readInt32BE(0), out };
}
const id4 = (n) => { const b = Buffer.alloc(4); b.writeUInt32BE(n); return b; };
const first = frame(); await swap(7, -1, first);                                    // a 4.5 device leaves a message
const a = await line(0xa1), b = await line(0xb2), c = await line(0xc3, -1, 0);
assert.equal(hex(a.of(1)[0].slice(5)), hex(first), "backlog");
assert.equal(a.of(4).length, 1);
assert.equal(a.of(6).at(-1).length, 1 + 15, "three online");
const m = frame(); a.send([1], m); await wait(150);
assert.equal(a.of(5).length, 1, "ack"); assert.equal(hex(b.of(1).at(-1).slice(5)), hex(m)); assert.equal(hex(c.of(1).at(-1).slice(5)), hex(m));
assert.equal(a.of(1).length, 1, "no echo");
a.send([1], m); await wait(150);
assert.equal(a.of(5).length, 2); assert.equal(b.of(1).length, 2, "repeat not passed on");
assert.deepEqual((await swap(9, -1)).out, [hex(first), hex(m)], "4.5 device still gets both");
const old = frame(); await swap(7, 0, old); await wait(150);
assert.equal(hex(b.of(1).at(-1).slice(5)), hex(old), "4.5 to 4.6 at once");
const v = frame(400); a.send([2, 1], id4(0xb2), v); await wait(150);
assert.equal(hex(b.of(2)[0].slice(1)), hex(v)); assert.equal(c.of(2).length, 0);
a.send([2, 1], id4(0xc3), v); await wait(100); assert.equal(c.of(2).length, 0, "messages-only never gets voice");
b.send([3], frame()); await wait(100); assert.equal(a.of(3).length, 1); assert.equal(c.of(3).length, 0);
b.send([7], frame()); await wait(100); assert.equal(a.of(3).length, 2); assert.equal(c.of(3).length, 1, "help reaches everybody");
a.ws.send("p"); await wait(100); assert.ok(a.got.includes("o"), "keep-alive");
a.send([2, 1], id4(0xb2), frame(2500)); a.send([2, 200], id4(1)); a.send([1]); a.send([1], frame(201)); a.send([9, 9]); a.send([]); await wait(150);
assert.equal(b.of(2).length, 1, "nonsense dropped"); assert.ok(!a.closed);
let before = b.of(2).length; for (let i = 0; i < 200; i++) a.send([2, 1], id4(0xb2), frame(50)); await wait(400);
assert.ok(b.of(2).length - before <= 75, "flood held back: " + (b.of(2).length - before));
const b2 = await line(0xb2); await wait(200); assert.ok(b.closed, "older line of the same device ends"); assert.equal(a.of(6).at(-1).length, 16);
b2.ws.close(); await wait(300); assert.equal(a.of(6).at(-1).length, 11, "leaver gone");
const b3 = await line(0xb2, a.of(5)[0][4]); assert.equal(b3.of(1).length, 1, "only what it missed");
assert.equal((await fetch(`${base}/${tag}/live/a/0/1`)).status, 426); assert.equal((await fetch(`${base}/x/live/a/0/1`)).status, 404);
const t = performance.now(); a.send([1], frame()); while (b3.of(1).length < 2) await wait(5); console.log("message delivered in", Math.round(performance.now() - t), "ms");
console.log("RELAY PASSED"); process.exit(0);
