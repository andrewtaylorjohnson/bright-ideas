# Bright Ideas live sync

One small server (a Cloudflare Worker with one Durable Object) holds the user's canvases and
passes each change to every other paired device within a second. Every device keeps its own full
copy and works offline; the server is only where they meet.

## Records

Everything synced is a **record**: a key, a JSON value (or `null` once deleted), and when and
where it was last changed.

| key | value |
|---|---|
| `canvas/<canvasId>` | `{"name": ..., "folder": ..., "createdAt": ...}` (null: the canvas was deleted) |
| `order/<canvasId>` | the canvas's element ids, bottom to top |
| `el/<canvasId>/<elementId>` | one element, exactly as `canvas.json` stores it (null: deleted) |
| `folder/<folderId>` | one folder, as `folders.json` stores it (null: deleted) |

Pictures and clips are files, uploaded once (`PUT /api/media/<canvasId>/<name>`) before the
element that uses them; their names are random, so a file never changes.

The pan and zoom of each canvas are not synced: each device keeps its own view.

```json
{"key": "el/c1/e7", "value": {...}, "ts": 1734400000123, "dev": "a1b2c3", "seq": 42}
```

- `ts`: a hybrid clock in milliseconds: the device's clock, but always above any `ts` it has seen,
  so a device whose clock is behind still writes later changes after earlier ones.
- `dev`: the device that made the change (breaks ties between equal `ts`).
- `seq`: given by the server, counting up with every accepted change.

**The latest change wins, record by record** (higher `ts`, then higher `dev`). Two devices
editing different things in the same canvas both keep their edits; two devices editing the same
element end up with the later edit. An element missing from `order` (added on another device at
the same time) goes on top.

## Devices

A device keeps, per key, the `ts`/`dev` and a hash of the value it last synced ("known"), plus the
highest `seq` it has seen. Its own edits are found by comparing its canvases with "known": anything
different is pushed. So edits made offline need no queue: they're simply different from "known"
when it reconnects.

## Talking to the server

All under `/api/`; every call but `setup` and `pair/finish` carries `Authorization: Bearer <token>`
(the WebSocket: `?token=`, since browsers can't set headers on one).

- `POST setup` `{secret, device}` → `{token, deviceId}`: the first device, with the server's
  `SETUP_SECRET`.
- `POST pair/start` → `{code, expiresAt}`: a paired device asks for a 6-digit code (5 minutes)
  for a new one, and shows it (and a QR code of `{"url":..., "code":...}`).
- `POST pair/finish` `{code, device}` → `{token, deviceId}`.
- `GET sync` (WebSocket):
  - client: `{"t":"hello","since":<seq>}`
  - server: `{"t":"changes","records":[...],"seq":<seq>}` (everything since, then each new change
    as it's accepted, to every device including the one that sent it)
  - client: `{"t":"push","id":<n>,"records":[{key,value,ts,dev}...]}`
  - server: `{"t":"ack","id":<n>}` (after the resulting `changes`)
- `PUT media/<canvasId>/<name>`, `GET media/<canvasId>/<name>`.
