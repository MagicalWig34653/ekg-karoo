"""Erzeugt core/src/main/resources/ekg/mitbih-100.i16: 60 s, Ableitung MLII, 130 Hz, Mikrovolt, int16 little-endian.
Aufruf: python3 -I tools/mitbih.py <Ordner mit 100.dat> <Zieldatei>. Quelle und Lizenz: QUELLE.md neben der Zieldatei."""
import struct, sys

raw = open(sys.argv[1] + "/100.dat", "rb").read(360 * 61 * 3)
# WFDB-Format 212, zwei Kanäle: je 3 Byte ein Wert pro Kanal; der erste Kanal ist MLII
uv = []
for i in range(0, len(raw), 3):
    v = raw[i] | (raw[i + 1] & 0x0F) << 8
    v -= 4096 if v > 2047 else 0
    uv.append((v - 1024) * 1000 / 200)  # 200 Schritte je mV, Nullpunkt 1024

out = []
for n in range(60 * 130):
    t = n * 360 / 130
    i = int(t)
    # Mittel über 3 Werte gegen Alias, dann linear auf 130 Hz
    a, b = (sum(uv[max(0, k - 1):k + 2]) / len(uv[max(0, k - 1):k + 2]) for k in (i, i + 1))
    out.append(round(a + (b - a) * (t - i)))
open(sys.argv[2], "wb").write(struct.pack("<%dh" % len(out), *out))
