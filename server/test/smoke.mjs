// Drives a running local server (`npm run dev`) as two devices: `node test/smoke.mjs`.
const base = "http://127.0.0.1:8787/api/";
const wsBase = "ws://127.0.0.1:8787/api/sync?token=";
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const post = async (p, body, token) =>
  (await fetch(base + p, {
    method: "POST",
    headers: { "content-type": "application/json", ...(token ? { Authorization: "Bearer " + token } : {}) },
    body: JSON.stringify(body),
  })).json();
const open = (t) => new Promise((res) => {
  const ws = new WebSocket(wsBase + t);
  const msgs = [];
  ws.onmessage = (e) => msgs.push(JSON.parse(e.data));
  ws.onopen = () => res({ ws, msgs });
});
// the server keeps what earlier runs sent: this run uses a canvas id of its own
const c = "smoke-" + Date.now();
let failed = 0;
const check = (what, ok) => { console.log((ok ? "ok   " : "FAIL ") + what); if (!ok) failed++; };

const a = await post("setup", { secret: "local-test-secret", device: "A" });
check("setup with the secret gives a token", !!a.token && !!a.deviceId);
check("setup with a wrong secret is refused", !!(await post("setup", { secret: "nope" })).error);
const { code } = await post("pair/start", {}, a.token);
const b = await post("pair/finish", { code, device: "B" });
check("pairing with a code gives a token", !!b.token);
check("a code works once", !!(await post("pair/finish", { code })).error);

const A = await open(a.token), B = await open(b.token);
A.ws.send(JSON.stringify({ t: "hello", since: 0 }));
B.ws.send(JSON.stringify({ t: "hello", since: 0 }));
await wait(300);
const start = A.msgs.filter((m) => m.t === "changes").pop().seq; // catch-up can take several messages
A.ws.send(JSON.stringify({ t: "push", id: 1, records: [{ key: `el/${c}/e1`, value: { text: "hi" }, ts: 1000, dev: "x" }] }));
await wait(300);
check("B hears A's change live", B.msgs.some((m) => m.t === "changes" && m.records.some((r) => r.key === `el/${c}/e1` && r.dev === a.deviceId)));
B.ws.send(JSON.stringify({ t: "push", id: 2, records: [
  { key: `el/${c}/e1`, value: { text: "older" }, ts: 999, dev: "y" },
  { key: `el/${c}/e2`, value: null, ts: 5, dev: "y" },
] }));
await wait(300);
const lastB = A.msgs.filter((m) => m.t === "changes").pop();
check("an older change loses, a new key is taken", lastB.records.length === 1 && lastB.records[0].key === `el/${c}/e2`);
check("pushes are acked", B.msgs.some((m) => m.t === "ack" && m.id === 2));

const C = await open(a.token);
C.ws.send(JSON.stringify({ t: "hello", since: start }));
await wait(300);
const caught = C.msgs.filter((m) => m.t === "changes").flatMap((m) => m.records).map((r) => r.key + "=" + JSON.stringify(r.value)).join(" ");
check("a late device catches up: " + caught, caught === `el/${c}/e1={"text":"hi"} el/${c}/e2=null`);

const put = await fetch(base + "media/c1/p.jpg", { method: "PUT", headers: { Authorization: "Bearer " + a.token }, body: new Uint8Array([1, 2, 3]) });
const got = new Uint8Array(await (await fetch(base + "media/c1/p.jpg", { headers: { Authorization: "Bearer " + b.token } })).arrayBuffer());
check("media goes up and comes down", put.status === 200 && got.join() === "1,2,3");
check("nothing without a token", (await fetch(base + "media/c1/p.jpg")).status === 401);

[A, B, C].forEach((x) => x.ws.close());
console.log(failed ? `${failed} failed` : "all passed");
process.exit(failed ? 1 : 0);
