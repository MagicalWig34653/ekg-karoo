# Übergabe EKG Karoo, Stufe 1

Stand 9.12.2026, Schritt 1 von Stufe 1 fertig (Auftrag f-b14e2910, Karte CDD3701B-CD27-4C4E-A16F-87B31774D47C).

## Fertig (Schritt 1)
- Gerüst: Gradle-Multiprojekt, Modul `:core` (reines Kotlin).
- `EcgSimulator` (130 Hz, µV, deterministisch, `skip` für Funkaussetzer), Schnittstelle `SampleSource` (hier später der H10-Adapter).
- `Journal` (Format in `Journal.kt`), `JournalWriter`, `JournalReader`, `Journal.recover`.
- `Recorder`: Blöcke 5 s, Lücken als Indexsprung, Marker sofort, Auto-Pause hält nie an.
- Tests (19, grün): Simulator, Journal inkl. Abschneiden an jeder Byte-Stelle, Recorder, **CrashTest mit echtem Prozess-Kill**.

## Fertig (Schritt 2, Kern-Rest)
- 2a EDF+/CSV-Export mit SHA-256 (`Exporter`): EDF+C mit Anmerkungen Marker/Luecke (Lücken als −32768 + Anmerkung), CSV nur echte Werte, Ereignisdatei, alles-oder-nichts, Merker `.exported`. Test mit eigenem EDF-Leser.
- 2b `RecordingStore`: Liste (neueste zuerst: Dauer, Lücken, Marker, Zustand, exportiert), Detail, Rettung beim Start (laufende Aufnahme ausgenommen), Löschen nur mit `confirmed = true` plus `DeletePrompt` (Datum, Dauer, exportiert). Kein Aufräumen von selbst (Test).
- 2c `RecordingSession`: Start mit der Fahrt/von Hand, STOPP zweimal (Wartezeit 5 s), „Weiter aufzeichnen“ 5 min in derselben, bis dahin offenen Datei (Lücke sichtbar, Absturz rettbar), Ende der Fahrt schließt sofort, Auto-Pause hält nie an, Marker nur beim Aufzeichnen. Zeit über `clock`, Fristen über `tick()`.
- 2d `ContactMonitor` (Kontaktampel: 10 s prüfen, gut/schlecht/kein Signal, Meldung einmal je Aufzeichnung, 8 s sichtbar), `StorageMonitor` (Warnung < 500 MB, Restzeit, Lesefehler → unbekannt), `Recorder` übersteht Schreibfehler (Werte bleiben im Speicher, `writeError`) und zählt Lücken/Marker/Werte fürs Feld (`JournalSink` als Naht).
- 2e `StrapAdapter` (Naht zum H10), `SimulatedStrap` (Funkaussetzer), `StrapPipeline` (Wiederverbinden 1/2/4/8/15 s, Kontaktampel am Strom, nichts in der Stopp-Zeit), `RecordingSession.stats()` fürs Feld. E2E: Simulator → Pipeline → Journal → Export, Lücke ehrlich, jeder Wert gleich der Quelle.

**Kern komplett.** Offen für Stufe 1 bleibt alles mit Android (`:app`), siehe unten.

## Testen
```
export JAVA_HOME=~/.gradle/jdks/eclipse_adoptium-25-aarch64-os_x.2/jdk-25.0.5+8/Contents/Home
~/Development/orchestrator/tools/sparsam ./gradlew :core:test
```

## Nächste Schritte (Reihenfolge)
1. (erledigt, siehe 2a–2e) Weiteres im `:core`: EDF+- und CSV-Export mit Prüfsumme (Test: EDF+ wieder einlesen, Marker als Annotationen), Liste/Detail-Modell, Löschen mit Rückfrage-Daten, STOPP-Zweimal-Logik und „Weiter aufzeichnen“ (5 min; braucht Wiederöffnen eines geschlossenen Journals), Kontaktampel (10 s), Speicherwarnung (< 500 MB), Wiederverbinden/Lücken.
2. `:app` (Android): braucht `io.hammerhead:karoo-ext` (GitHub Packages, ohne Token 401, siehe KarooFuel `settings.gradle.kts`) → **Zugang klären, Frage an die Karte** (nichts umgehen). Zusätzlich fehlt ein Emulator-System-Image (`~/Library/Android/sdk/system-images` leer, nur Plattformen 35 und 36.1) und ein AVD.
3. Datenfeld „EKG“ klein/groß, Liste/Detail, Einstellungen, hell/dunkel, Bilder aller Zustände (Mockups unter `orchestrator/runtime/ekg-konzept/mockups`), Rundentaste/Controller-Taste, USB-Export.
4. Anleitung T1 bis T3 für Linos Gerät; Abnahme.

## Offen / Hinweise
- Nichts am Gurt geprüft; „läuft mit Beispieldaten“ heißt nicht „läuft am Gurt“.
- post_progress war in diesem Lauf nicht möglich (Todolino-Anmeldung fehlt): Text steht in der Rückmeldung.
