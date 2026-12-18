# Übergabe EKG Karoo (Stufe 1) und iPhone-App (Grundfunktion)

Stand 18.12.2026 (Aufträge f-6edaa6fb und f-930d45eb, Karte CDD3701B-CD27-4C4E-A16F-87B31774D47C). Entscheidungen: `docs/entscheidungen.md`.

## Fertig
- `:core` (Kotlin Multiplatform für jvm und iOS, 105 Tests): Journal, Simulator, Export EDF+/CSV/SHA-256, Liste/Löschen, Ablauf (STOPP zweimal,
  Weiter aufzeichnen), Kontaktampel, Speicherwarnung, Wiederverbinden, `EkgEngine` (Feldzustände), H10-Paketformat.
- `:app`: Karoo-Erweiterung (Feld klein/groß, Fahrtzustand, Rundentaste, Controller-Taste, Kontaktmeldung), Seiten
  Gurt/Kontakt, Aufzeichnungen/Detail/Löschen, USB-Export, Einstellungen, Vorschau, H10-Adapter.
- E2E im Emulator hell und dunkel (6 Abläufe), Bilder in `docs/bilder`, Bögen in `docs/boegen`.
- Anleitung `docs/anleitung-t1-t3.md`.
- `ios/`: iPhone-App (SwiftUI) auf demselben Kern: Gurt wählen (Polar H10, Beispieldaten, MIT-BIH), aufzeichnen mit
  Kurve, Marker, STOPP; Liste, Detail mit EKG-Ausschnitten, Export EDF+/CSV/Prüfsumme (Dateien-App, Teilen), Löschen.
  E2E mit 5 Abläufen, Bilder hell und dunkel in `docs/bilder/iphone/`.
- Nachforderung der Abnahme: Update-Erkennung (`Updates.kt`, `tools/manifest.sh`), Gurt-Akku im großen Feld,
  MIT-BIH als zweite Beispielquelle, überall „Gurt“, Restzeit nach STOPP.

## Testen
```
export JAVA_HOME=~/.gradle/jdks/eclipse_adoptium-25-aarch64-os_x.2/jdk-25.0.5+8/Contents/Home
~/Development/orchestrator/tools/sparsam ./gradlew :core:test
python3 -I ~/Development/orchestrator/tools/sim-sperre.py -- ~/Development/orchestrator/tools/sparsam tools/e2e.sh
java tools/Bogen.java docs/bilder docs/boegen   # java = $JAVA_HOME/bin/java
python3 -I ~/Development/orchestrator/tools/sim-sperre.py -- ~/Development/orchestrator/tools/sparsam tools/ios-e2e.sh
```
iPhone: `cd ios && xcodegen generate`, dann `EKG.xcodeproj` öffnen. Der iOS-E2E legt einen eigenen Simulator an und
löscht ihn wieder. Die erste Übersetzung lädt Kotlin/Native (~/.konan).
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

## iPhone: nicht geprüft / offen
- Nichts auf einem echten iPhone, nichts am H10: Suche, Verbinden, Aufzeichnen im Hintergrund (Bildschirm aus).
  `ios/EKG/Bluetooth.swift` ist nach der Polar-Doku gebaut.
- Im Test vorgetäuscht (Startargumente und Signal nur im Debug-Bau, `ios/EKG/DebugOptions.swift`): Bluetooth-Zustände,
  gefundener Gurt, Gurtverlust, gescheiterter und langsamer Export, hell/dunkel (`XCUIDevice.appearance` wirkt im
  iOS-27-Simulator nicht).
- Größte Schriftstufen und VoiceOver nicht geprüft.
- Wiederverbinden bei ausgeschaltetem Bildschirm ist nur überlegt, nicht erprobt (offener Verbindungsversuch).
- Für den App Store fehlt noch ein Datenschutz-Manifest (`PrivacyInfo.xcprivacy`).
- Ohne Funk läuft im Hintergrund kein Takt: mit Beispieldaten entsteht dann eine Lücke (mit H10 treiben die Pakete).
- TestFlight: Es gibt keinen App-Eintrag in App Store Connect für `de.linolaske.ekg`; nicht angelegt.

## Offen (nicht Teil der DoD)
Kleine Kurve je Marker (Kann), Zusammenfassung in der FIT-Datei.
