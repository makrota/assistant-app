import os
import struct
import zlib


def crc32(data):
    return zlib.crc32(data) & 0xFFFFFFFF


def chunk(tag, data):
    return (
        struct.pack(">I", len(data))
        + tag
        + data
        + struct.pack(">I", crc32(tag + data))
    )


def make_icon(size, path):
    rows = []
    half = size / 2
    for y in range(size):
        row = b"\x00"
        cy = (y - half) / size
        for x in range(size):
            cx = (x - half) / size
            d = (cx * cx + cy * cy) ** 0.5
            if d > 0.5:
                r, g, b = 18, 18, 28
            else:
                t = (cx + cy + 1) / 2
                r = round(79 + (124 - 79) * t)
                g = round(70 + (108 - 70) * t)
                b = round(229 + (255 - 229) * t)
                bar_w = 0.07
                gap = 0.145
                idx = round(cx / gap)
                if abs(idx) <= 2:
                    bx = idx * gap
                    h = 0.28 if idx == 0 else 0.28 * 0.62
                    if abs(cx - bx) <= bar_w / 2 and abs(cy) <= h:
                        r, g, b = 255, 255, 255
            row += bytes((r, g, b, 255))
        rows.append(row)
    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    png = (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(b"".join(rows), 9))
        + chunk(b"IEND", b"")
    )
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)
    print("written", path, len(png), "bytes")


make_icon(192, "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png")