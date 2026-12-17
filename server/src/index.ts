/**
 * Bright Ideas live sync: one Durable Object ("the library") holds every record (see
 * PROTOCOL.md) in its SQLite storage and passes each accepted change to every connected device
 * over WebSockets. Pictures and audio clips are kept in the same storage, in pieces (no R2, so
 * the free plan needs no card).
 */
import { DurableObject } from "cloudflare:workers";

export interface Env {
  LIBRARY: DurableObjectNamespace<Library>;
  /** Lets the first device pair itself (and any later one, if all others are lost). */
  SETUP_SECRET?: string;
}

interface Rec {
  key: string;
  value: unknown;
  ts: number;
  dev: string;
  seq?: number;
}

/** What each open WebSocket remembers across hibernation. */
interface Attachment {
  device: string;
}

const PAIR_MINUTES = 5;
/** Changes sent in one message when catching up. */
const BATCH = 500;
/** ...and at most about this many bytes (a WebSocket message can be 1 MB). */
const BATCH_BYTES = 512 * 1024;
/** A stored media file can be at most this big (an hour-long clip is about 115 MB, so ~15 minutes). */
const MAX_MEDIA_BYTES = 30 * 1024 * 1024;
/** Media is stored in pieces of this size (a SQLite row can hold 2 MB). */
const CHUNK = 1024 * 1024;

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    const url = new URL(req.url);
    if (!url.pathname.startsWith("/api/")) {
      // the website's files are served before this runs (wrangler.jsonc "assets"); anything else isn't here
      return new Response("Not found", { status: 404, headers: { "content-type": "text/plain" } });
    }
    const lib = env.LIBRARY.get(env.LIBRARY.idFromName("main"));
    return lib.fetch(req);
  },
} satisfies ExportedHandler<Env>;

export class Library extends DurableObject<Env> {
  private sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS records (
        key TEXT PRIMARY KEY, value TEXT, ts INTEGER NOT NULL, dev TEXT NOT NULL, seq INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS records_seq ON records(seq);
      CREATE TABLE IF NOT EXISTS devices (
        id TEXT PRIMARY KEY, token_hash TEXT NOT NULL UNIQUE, name TEXT NOT NULL, created INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS pairing (code TEXT PRIMARY KEY, expires INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS media (name TEXT PRIMARY KEY, size INTEGER NOT NULL, chunks INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS media_chunks (
        name TEXT NOT NULL, n INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY (name, n)
      );
    `);
  }

  async fetch(req: Request): Promise<Response> {
    const url = new URL(req.url);
    const path = url.pathname.slice("/api/".length);
    try {
      if (path === "setup" && req.method === "POST") return await this.setup(req);
      if (path === "pair/finish" && req.method === "POST") return await this.pairFinish(req);

      const token = url.searchParams.get("token") ?? bearer(req);
      const device = token ? await this.deviceFor(token) : null;
      if (!device) return json({ error: "not paired" }, 401);

      if (path === "sync") return this.openSocket(req, device);
      if (path === "pair/start" && req.method === "POST") return this.pairStart();
      if (path === "devices" && req.method === "GET") return this.devices();
      if (path.startsWith("devices/") && req.method === "DELETE") return this.forget(path.slice(8));
      if (path.startsWith("media/")) return await this.media(req, path.slice(6));
      return json({ error: "not found" }, 404);
    } catch (e) {
      return json({ error: String(e) }, 400);
    }
  }

  // ---- devices and pairing ----

  private async setup(req: Request): Promise<Response> {
    const { secret, device } = await req.json<{ secret?: string; device?: string }>();
    const expected = this.env.SETUP_SECRET;
    if (!expected || !secret || !(await sameSecret(secret, expected))) return json({ error: "wrong secret" }, 403);
    return json(await this.addDevice(device));
  }

  private pairStart(): Response {
    const now = Date.now();
    this.sql.exec("DELETE FROM pairing WHERE expires < ?", now);
    const code = String(100000 + (crypto.getRandomValues(new Uint32Array(1))[0] % 900000));
    const expires = now + PAIR_MINUTES * 60_000;
    this.sql.exec("INSERT OR REPLACE INTO pairing (code, expires) VALUES (?, ?)", code, expires);
    return json({ code, expiresAt: expires });
  }

  private async pairFinish(req: Request): Promise<Response> {
    const { code, device } = await req.json<{ code?: string; device?: string }>();
    const now = Date.now();
    const row = this.sql.exec<{ expires: number }>("SELECT expires FROM pairing WHERE code = ?", String(code ?? "")).toArray()[0];
    if (!row || row.expires < now) return json({ error: "wrong or expired code" }, 403);
    this.sql.exec("DELETE FROM pairing WHERE code = ?", String(code));
    return json(await this.addDevice(device));
  }

  private async addDevice(name?: string): Promise<{ token: string; deviceId: string }> {
    const token = randomHex(32);
    const deviceId = randomHex(4);
    this.sql.exec(
      "INSERT INTO devices (id, token_hash, name, created) VALUES (?, ?, ?, ?)",
      deviceId, await sha256(token), (name ?? "Device").slice(0, 60), Date.now(),
    );
    return { token, deviceId };
  }

  private async deviceFor(token: string): Promise<string | null> {
    const row = this.sql.exec<{ id: string }>("SELECT id FROM devices WHERE token_hash = ?", await sha256(token)).toArray()[0];
    return row?.id ?? null;
  }

  private devices(): Response {
    const rows = this.sql.exec("SELECT id, name, created FROM devices ORDER BY created").toArray();
    return json({ devices: rows });
  }

  private forget(id: string): Response {
    this.sql.exec("DELETE FROM devices WHERE id = ?", id);
    for (const ws of this.ctx.getWebSockets()) {
      if ((ws.deserializeAttachment() as Attachment | null)?.device === id) ws.close(4001, "unpaired");
    }
    return json({ ok: true });
  }

  // ---- media (pictures and clips) ----

  private async media(req: Request, name: string): Promise<Response> {
    // <canvasId>/<file>, both plain names
    if (!/^[\w.-]+\/[\w.-]+$/.test(name)) return json({ error: "bad name" }, 400);
    if (req.method === "PUT") {
      const len = Number(req.headers.get("content-length") ?? "0");
      if (len > MAX_MEDIA_BYTES) return json({ error: "too big" }, 413);
      const bytes = new Uint8Array(await req.arrayBuffer());
      if (bytes.length > MAX_MEDIA_BYTES) return json({ error: "too big" }, 413);
      const chunks = Math.ceil(bytes.length / CHUNK);
      this.ctx.storage.transactionSync(() => {
        this.sql.exec("DELETE FROM media_chunks WHERE name = ?", name);
        for (let n = 0; n < chunks; n++) {
          this.sql.exec("INSERT INTO media_chunks (name, n, data) VALUES (?, ?, ?)", name, n, bytes.subarray(n * CHUNK, (n + 1) * CHUNK));
        }
        this.sql.exec("INSERT OR REPLACE INTO media (name, size, chunks) VALUES (?, ?, ?)", name, bytes.length, chunks);
      });
      return json({ ok: true });
    }
    if (req.method === "GET" || req.method === "HEAD") {
      const row = this.sql.exec<{ size: number; chunks: number }>("SELECT size, chunks FROM media WHERE name = ?", name).toArray()[0];
      if (!row) return new Response(null, { status: 404 });
      const headers = { "content-length": String(row.size), "content-type": "application/octet-stream" };
      if (req.method === "HEAD") return new Response(null, { headers });
      const out = new Uint8Array(row.size);
      let at = 0;
      for (const c of this.sql.exec<{ data: ArrayBuffer }>("SELECT data FROM media_chunks WHERE name = ? ORDER BY n", name)) {
        const part = new Uint8Array(c.data);
        out.set(part, at);
        at += part.length;
      }
      return new Response(out, { headers });
    }
    return json({ error: "bad method" }, 405);
  }

  // ---- live sync ----

  private openSocket(req: Request, device: string): Response {
    if (req.headers.get("Upgrade") !== "websocket") return json({ error: "expected a WebSocket" }, 426);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ device } satisfies Attachment);
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const att = ws.deserializeAttachment() as Attachment | null;
    if (!att) return ws.close(4001, "not paired");
    // a device unpaired since the socket opened can't go on
    if (!this.sql.exec("SELECT 1 FROM devices WHERE id = ?", att.device).toArray().length) return ws.close(4001, "unpaired");
    let msg: any;
    try {
      msg = JSON.parse(typeof message === "string" ? message : new TextDecoder().decode(message));
    } catch {
      return;
    }
    if (msg.t === "hello") this.catchUp(ws, Number(msg.since) || 0);
    else if (msg.t === "push") this.push(ws, att.device, msg.id, Array.isArray(msg.records) ? msg.records : []);
  }

  async webSocketClose(ws: WebSocket, code: number): Promise<void> {
    try { ws.close(code, "bye"); } catch { /* already closed */ }
  }

  /** Sends everything changed since [since], in messages of at most [BATCH] records or [BATCH_BYTES]. */
  private catchUp(ws: WebSocket, since: number): void {
    const cursor = this.sql.exec<{ key: string; value: string | null; ts: number; dev: string; seq: number }>(
      "SELECT key, value, ts, dev, seq FROM records WHERE seq > ? ORDER BY seq", since,
    );
    let records: Rec[] = [];
    let bytes = 0;
    let seq = since;
    for (const row of cursor) {
      records.push(toRec(row));
      bytes += row.key.length + (row.value?.length ?? 4) + 40;
      seq = row.seq;
      if (records.length >= BATCH || bytes >= BATCH_BYTES) {
        ws.send(JSON.stringify({ t: "changes", records, seq }));
        records = [];
        bytes = 0;
      }
    }
    // the last message (perhaps empty) carries the latest seq, so a device that's up to date knows it
    ws.send(JSON.stringify({ t: "changes", records, seq: Math.max(seq, this.seq()) }));
  }

  /** Takes in a device's changes: each one wins only if it's later than what's stored. */
  private push(ws: WebSocket, device: string, id: unknown, incoming: Rec[]): void {
    const accepted: Rec[] = [];
    let seq = this.seq();
    for (const r of incoming) {
      if (typeof r?.key !== "string" || typeof r.ts !== "number") continue;
      const dev = device; // the device that sent it, whatever it claims
      const old = this.sql.exec<{ ts: number; dev: string }>("SELECT ts, dev FROM records WHERE key = ?", r.key).toArray()[0];
      if (old && (old.ts > r.ts || (old.ts === r.ts && old.dev >= dev))) continue;
      seq += 1;
      const value = r.value === null || r.value === undefined ? null : JSON.stringify(r.value);
      this.sql.exec(
        "INSERT OR REPLACE INTO records (key, value, ts, dev, seq) VALUES (?, ?, ?, ?, ?)",
        r.key, value, r.ts, dev, seq,
      );
      accepted.push({ key: r.key, value: r.value ?? null, ts: r.ts, dev, seq });
    }
    this.sql.exec("INSERT OR REPLACE INTO meta (k, v) VALUES ('seq', ?)", seq);
    if (accepted.length) {
      const out = JSON.stringify({ t: "changes", records: accepted, seq });
      for (const other of this.ctx.getWebSockets()) {
        try { other.send(out); } catch { /* it's going away */ }
      }
    }
    ws.send(JSON.stringify({ t: "ack", id, seq }));
  }

  private seq(): number {
    return this.sql.exec<{ v: number }>("SELECT v FROM meta WHERE k = 'seq'").toArray()[0]?.v ?? 0;
  }
}

function toRec(r: { key: string; value: string | null; ts: number; dev: string; seq: number }): Rec {
  return { key: r.key, value: r.value === null ? null : JSON.parse(r.value), ts: r.ts, dev: r.dev, seq: r.seq };
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
}

function bearer(req: Request): string | null {
  const h = req.headers.get("Authorization");
  return h?.startsWith("Bearer ") ? h.slice(7) : null;
}

function randomHex(bytes: number): string {
  return [...crypto.getRandomValues(new Uint8Array(bytes))].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function sha256(s: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** Compares secrets without giving away how much matched. */
async function sameSecret(a: string, b: string): Promise<boolean> {
  const [x, y] = await Promise.all([sha256(a), sha256(b)]);
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x.charCodeAt(i) ^ y.charCodeAt(i);
  return diff === 0;
}
