"""Draws the EKG paper of the data field once: 1 s x 0,5 mV as a tile of 160 x 50 px, light and dark. Usage: python3 -I tools/grid.py"""
import pathlib, struct, zlib

W, H = 160, 50
res = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res"


def rgb(s):
    return bytes.fromhex(s)


def tile(paper, minor, major):
    rows = b""
    for y in range(H):
        row = b""
        for x in range(W):
            row += rgb(major if x == 0 or y == 0 else minor if x % 32 == 0 or y % 10 == 0 else paper)
        rows += b"\0" + row
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b"")


# same values as paper, grid_minor and grid_major in values/colors.xml and values-night/colors.xml
(res / "drawable-nodpi/grid_px.png").write_bytes(tile("fffaf8", "f6dfd9", "e9b9ae"))
(res / "drawable-night-nodpi/grid_px.png").write_bytes(tile("1b1716", "2c2120", "54352f"))
