# Übergabe EKG Karoo (Stufe 1)

Stand 18.12.2026 (Aufträge f-6edaa6fb und f-930d45eb, Karte CDD3701B-CD27-4C4E-A16F-87B31774D47C). Entscheidungen: `docs/entscheidungen.md`.

## Fertig
- `:core` (Kotlin Multiplatform für jvm und iOS, 105 Tests): Journal, Simulator, Export EDF+/CSV/SHA-256, Liste/Löschen, Ablauf (STOPP zweimal,
  Weiter aufzeichnen), Kontaktampel, Speicherwarnung, Wiederverbinden, `EkgEngine` (Feldzustände), H10-Paketformat.
- `:app`: Karoo-Erweiterung (Feld klein/groß, Fahrtzustand, Rundentaste, Controller-Taste, Kontaktmeldung), Seiten
  Gurt/Kontakt, Aufzeichnungen/Detail/Löschen, USB-Export, Einstellungen, Vorschau, H10-Adapter.
- E2E im Emulator hell und dunkel (6 Abläufe), Bilder in `docs/bilder`, Bögen in `docs/boegen`.
- Anleitung `docs/anleitung-t1-t3.md`.
- iPhone-App: seit 20.12.2026 im eigenen privaten Repo `MagicalWig34653/ekg-ios` (Code, E2E, Bilder, Inventar, offene
  Punkte dort). Sie bindet dieses Repo als Submodul ein; Dateiformat und Testdaten werden nur hier in `core/` gepflegt.
  Änderungen am Kern, die iOS betreffen, erst mit dem E2E dort belegen.
- Nachforderung der Abnahme: Update-Erkennung (`Updates.kt`, `tools/manifest.sh`), Gurt-Akku im großen Feld,
  MIT-BIH als zweite Beispielquelle, überall „Gurt“, Restzeit nach STOPP.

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

## Frage an Lino
Updates brauchen eine Ablage, die ohne Anmeldung abrufbar ist (privates Repo reicht nicht). Bis zu seinem Ja ist
nichts veröffentlicht und keine Adresse eingebaut.

## Nicht geprüft
- Ob der Karoo selbst das Update über `MANIFEST_URL` anbietet und was er bei leerer Adresse tut.
- Nichts am Karoo, nichts am Gurt. Im Emulator gibt es kein Karoo-System: Fahrtzustand, Rundentaste, Controller-Taste,
  Meldung und Antippen in der Fahrt-App sind erst mit T1 bis T3 (und T8) belegt.
- Bluetooth-Suche mit echtem H10, H10-Adapter, Seite „Recht geben“: ohne Gerät nicht getestet.
- Im Test vorgetäuscht: Gurt-Eintrag (B02), Bluetooth aus (B03), langsamer Export (B23).

## Offen (nicht Teil der DoD)
Kleine Kurve je Marker (Kann), Zusammenfassung in der FIT-Datei.
