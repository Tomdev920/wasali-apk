#!/usr/bin/env python3
"""Generate a launcher icon PNG for a wrapped web app (no external libs)."""
import struct, sys, zlib, math

SIZE = int(sys.argv[2]) if len(sys.argv) > 2 else 432
OUT = sys.argv[1] if len(sys.argv) > 1 else 'ic_launcher.png'

BG = (168, 91, 56)      # accent
FG = (255, 252, 246)    # cream

def rounded_rect(x, y, w, h, r):
    # inside test for a rounded rectangle filling the canvas
    cx = min(max(x, r), w - r)
    cy = min(max(y, r), h - r)
    dx, dy = x - cx, y - cy
    return dx * dx + dy * dy <= r * r

def seg_dist(px, py, ax, ay, bx, by):
    vx, vy = bx - ax, by - ay
    wx, wy = px - ax, py - ay
    L = vx * vx + vy * vy
    t = 0.0 if L == 0 else max(0.0, min(1.0, (wx * vx + wy * vy) / L))
    dx, dy = px - (ax + t * vx), py - (ay + t * vy)
    return math.sqrt(dx * dx + dy * dy)

# glyph strokes in a 432-unit space, scaled to SIZE
S = SIZE / 432.0
STROKE = 26.0 * S
SEGS = [
    # <
    ((170, 138), (118, 216)), ((118, 216), (170, 294)),
    # /
    ((262, 128), (198, 304)),
    # >
    ((284, 138), (336, 216)), ((336, 216), (284, 294)),
]
SEGS = [((a[0] * S, a[1] * S), (b[0] * S, b[1] * S)) for a, b in SEGS]

radius = SIZE * 0.22
rows = []
for y in range(SIZE):
    row = bytearray()
    row.append(0)  # filter type 0
    for x in range(SIZE):
        if not rounded_rect(x + 0.5, y + 0.5, SIZE, SIZE, radius):
            row += bytes((0, 0, 0, 0))
            continue
        d = min(seg_dist(x + 0.5, y + 0.5, a[0], a[1], b[0], b[1]) for a, b in SEGS)
        if d <= STROKE / 2:
            row += bytes((FG[0], FG[1], FG[2], 255))
        else:
            row += bytes((BG[0], BG[1], BG[2], 255))
    rows.append(bytes(row))
raw = b''.join(rows)

def chunk(tag, data):
    return (struct.pack('>I', len(data)) + tag + data +
            struct.pack('>I', zlib.crc32(tag + data) & 0xffffffff))

png = (b'\x89PNG\r\n\x1a\n' +
       chunk(b'IHDR', struct.pack('>IIBBBBB', SIZE, SIZE, 8, 6, 0, 0, 0)) +
       chunk(b'IDAT', zlib.compress(raw, 9)) +
       chunk(b'IEND', b''))
open(OUT, 'wb').write(png)
print('wrote %s %dx%d %d bytes' % (OUT, SIZE, SIZE, len(png)))
