"""Creates core/src/main/resources/ekg/mitbih-100.i16: 60 s, lead MLII, 130 Hz, microvolts, int16 little-endian.
Usage: python3 -I tools/mitbih.py <folder with 100.dat> <target file>. Source and license: SOURCE.md next to it."""
import struct, sys

raw = open(sys.argv[1] + "/100.dat", "rb").read(360 * 61 * 3)
# WFDB format 212, two channels: every 3 bytes hold one value per channel; the first channel is MLII
uv = []
for i in range(0, len(raw), 3):
    v = raw[i] | (raw[i + 1] & 0x0F) << 8
    v -= 4096 if v > 2047 else 0
    uv.append((v - 1024) * 1000 / 200)  # 200 steps per mV, zero at 1024

out = []
for n in range(60 * 130):
    t = n * 360 / 130
    i = int(t)
    # mean over 3 values against aliasing, then linear to 130 Hz
    a, b = (sum(uv[max(0, k - 1):k + 2]) / len(uv[max(0, k - 1):k + 2]) for k in (i, i + 1))
    out.append(round(a + (b - a) * (t - i)))
open(sys.argv[2], "wb").write(struct.pack("<%dh" % len(out), *out))
