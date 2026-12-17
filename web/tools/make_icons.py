"""Draws the site's app icon (a white light bulb on black) as PNGs, with no libraries:
`python tools/make_icons.py` from web/. Writes src/wasmJsMain/resources/icon-192.png and icon-512.png."""
import math, struct, zlib, os

def draw(n):
    ss = 3                      # samples per pixel side, for smooth edges
    px = []
    def ink(x, y):              # x, y in 0..1
        cx, cy = 0.5, 0.42
        w = 0.035                # line half-width
        d = math.hypot(x - cx, y - cy)
        r = 0.22
        # the glass: a ring, open at the bottom where it meets the neck
        if abs(d - r) < w and not (y > cy + 0.12 and abs(x - cx) < 0.11):
            return True
        # the neck: two sides down from the glass
        for side in (-1, 1):
            sx = cx + side * 0.11
            if abs(x - sx) < w and cy + 0.17 < y < 0.74:
                return True
        # the base: two bars and a small cap
        for by, half in ((0.70, 0.11), (0.78, 0.09)):
            if abs(y - by) < w and abs(x - cx) < half + w:
                return True
        if abs(y - 0.85) < w and abs(x - cx) < 0.05:
            return True
        return False
    for j in range(n):
        row = bytearray([0])
        for i in range(n):
            hits = sum(ink((i + (a + 0.5) / ss) / n, (j + (b + 0.5) / ss) / n) for a in range(ss) for b in range(ss))
            v = round(255 * hits / (ss * ss))
            row += bytes((v, v, v))
        px.append(bytes(row))
    raw = b"".join(px)
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")

out = os.path.join(os.path.dirname(__file__), "..", "src", "wasmJsMain", "resources")
for n in (192, 512):
    with open(os.path.join(out, f"icon-{n}.png"), "wb") as f:
        f.write(draw(n))
print("icons written")
