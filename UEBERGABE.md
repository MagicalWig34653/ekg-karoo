# Übergabe EKG Karoo, Stufe 1

Stand 16.12.2026 (Auftrag f-6edaa6fb, Karte CDD3701B-CD27-4C4E-A16F-87B31774D47C). Entscheidungen: `docs/entscheidungen.md`.

## Fertig
- `:core` (reines Kotlin, 83 Tests): Journal, Simulator, Export EDF+/CSV/SHA-256, Liste/Löschen, Ablauf (STOPP zweimal,
  Weiter aufzeichnen), Kontaktampel, Speicherwarnung, Wiederverbinden, `EkgEngine` (Feldzustände), H10-Paketformat.
- `:app`: Karoo-Erweiterung (Feld klein/groß, Fahrtzustand, Rundentaste, Controller-Taste, Kontaktmeldung), Seiten
  Gurt/Kontakt, Aufzeichnungen/Detail/Löschen, USB-Export, Einstellungen, Vorschau, H10-Adapter.
- E2E im Emulator hell und dunkel (6 Abläufe), Bilder in `docs/bilder`, Bögen in `docs/boegen`.
- Anleitung `docs/anleitung-t1-t3.md`.

## Testen
```
export JAVA_HOME=~/.gradle/jdks/eclipse_adoptium-25-aarch64-os_x.2/jdk-25.0.5+8/Contents/Home
~/Development/orchestrator/tools/sparsam ./gradlew :core:test
python3 -I ~/Development/orchestrator/tools/sim-sperre.py -- ~/Development/orchestrator/tools/sparsam tools/e2e.sh
java tools/Bogen.java docs/bilder docs/boegen   # java = $JAVA_HOME/bin/java
```
Einmalig nötig (am 16.12. eingerichtet): Image `system-images;android-31;default;arm64-v8a`, AVD `ekg-karoo`
(480×800, 300 dpi), `local.properties` mit `sdk.dir`, `gh auth login` für karoo-ext.
`org.gradle.vfs.watch=false`: Unter hoher Last übersah Gradle sonst Änderungen und baute Altes.

## Nicht geprüft
- Nichts am Karoo, nichts am Gurt. Im Emulator gibt es kein Karoo-System: Fahrtzustand, Rundentaste, Controller-Taste,
  Meldung und Antippen in der Fahrt-App sind erst mit T1 bis T3 (und T8) belegt.
- Bluetooth-Suche mit echtem H10, H10-Adapter, Seite „Recht geben“: ohne Gerät nicht getestet.
- Im Test vorgetäuscht: Gurt-Eintrag (B02), Bluetooth aus (B03), langsamer Export (B23).

## Offen (nicht Teil der DoD)
Gurt-Akku im Feld, MIT-BIH als zweite Signalquelle, kleine Kurve je Marker (Kann), Zusammenfassung in der FIT-Datei.
