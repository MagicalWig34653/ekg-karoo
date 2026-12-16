# Inventar Stufe 1 (f-6edaa6fb), Stand nach Nachforderung 16.12.

Bilder aus der echten App im Emulator (Android 12, 480×800). Je Bogen hell links, dunkel rechts. Alle Bögen sind neu
und ersetzen die früheren Anhänge 99C67045, 70C09086, 3EC836FB, 6E760BC8 und 6993C02C.

| Zustand | Bild | Anhang |
|---|---|---|
| Hier prüfen: Neue Version wird erkannt (B28–B30, B33, B34: keine Adresse, gefunden, Liste, aktuell, nicht erreichbar) | /Users/linolaske/Development/ekg-karoo/docs/boegen/5-updates.png | Brain |
| Hier prüfen: Gurt-Akku im großen Feld (B14), auch bei Gurt weg (B11) | /Users/linolaske/Development/ekg-karoo/docs/boegen/2-feld-gross-und-stoerungen.png | Brain |
| Hier prüfen: gestoppt nennt die Restzeit für „Weiter aufzeichnen“ (B13; Feld klein B08–B13) | /Users/linolaske/Development/ekg-karoo/docs/boegen/1-feld-fahrt.png | Brain |
| Hier prüfen: überall „Gurt“, Forschungs-EKG mit Quellenangabe (B31, B32; Einrichtung B01–B07) | /Users/linolaske/Development/ekg-karoo/docs/boegen/3-einrichtung.png | Brain |
| Hier prüfen: Erfolg nach der Hauptaktion (Export fertig, B24), „exportiert“ in Liste und Löschfrage (B26, B27; B18–B27) | /Users/linolaske/Development/ekg-karoo/docs/boegen/4-liste-und-export.png | Brain |

| Kriterium | Beleg |
|---|---|
| 1 | `:core` 91 Tests, 0 Fehler; `tools/e2e.sh hell dunkel` im Emulator je 7/7 OK; Commit auf origin/main |
| 2 | docs/bilder (hell und dunkel), docs/boegen (5 Bögen), docs/anleitung-t1-t3.md im Repo; Anhängen an Karte CDD3701B durch das Brain (keine Todolino-Anmeldung) |
