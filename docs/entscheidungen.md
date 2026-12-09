# Entscheidungen EKG Karoo (vertraulich, nur Lino; lokales Repo, kein Remote)

Grundlage: `~/Development/orchestrator/runtime/ekg-konzept/` (konzept-kurz.md gilt bei Widerspruch). Widerspruch zu dortigen Entscheidungen: keiner.

| Datum | Entscheidung | Grund |
|---|---|---|
| 9.12.2026 | Kern (`:core`) ist reines Kotlin/JVM ohne Android und ohne karoo-ext; die Karoo-Erweiterung (`:app`) kommt später obendrauf | Journal, Simulator und Absturztest laufen so in Sekunden am Mac; `karoo-ext` liegt auf GitHub Packages (401 ohne Token) |
| 9.12.2026 | Journal-Format v1: Kopf (19 Byte, CRC), Blöcke Typ/Länge/Nutzlast/CRC32; Werte i16 in µV; Lücke = Indexsprung, kein Füllwert | Konzept §4 „nie Werte erfinden“; Format steht in `Journal.kt` |
| 9.12.2026 | Jeder Block: ein Schreibaufruf, danach `fsync`; Marker sofort, nicht erst mit dem Block | höchstens die letzten 5 s gehen bei Absturz verloren |
| 9.12.2026 | Rettung schneidet hinter dem letzten heilen Block ab und schließt mit Grund RECOVERED; kaputte Stelle mitten in der Datei verwirft alles dahinter | Anhängen kennt keine Reparatur; Kopf kaputt → Fehler statt Raten |
| 9.12.2026 | Simulator: eigener synthetischer Generator, deterministisch aus (Startwert, Index); MIT-BIH erst später mit Quellenangabe | Konzept §7; Tests brauchen reproduzierbare Folgen und Aussetzer ohne Folgefehler |
| 9.12.2026 | Absturztest mit echtem Kind-Prozess und `destroyForcibly` (SIGKILL), nicht nur abgeschnittene Dateien | Auftrag: Absturz mitten in der Aufzeichnung ergibt heile Datei |
| 9.12.2026 | Auto-Pause hält nie an; `stopOnManualPause` ab Werk aus (im `Recorder`) | Konzept §2 |
| 9.12.2026 | Build: Gradle 9.9.1 (lokal vorhanden), JDK 25 (Gradle-JDK), Ziel JVM 17 | Android-Modul braucht später 17 |
| 9.12.2026 | EDF+C statt EDF+D; Lücken = Digitalwert −32768 plus Anmerkung „Luecke“ (Beginn, Dauer); echter Wert −32768 wird −32767; Zeiten UTC; CSV nur echte Werte, Marker/Lücken in `.ereignisse.csv`; Prüfsumme SHA-256 im sha256sum-Format | EDF+D kann Lücken nicht auf Sample-Genauigkeit; nichts erfinden, aber jeder Leser sieht die Lücke |
| 9.12.2026 | STOPP: Journal bleibt in den 5 Minuten „Weiter aufzeichnen“ offen (Ende-Block erst nach Ablauf, Fahrtende oder Beenden); erstes Tippen verfällt nach 5 s | gleiche Datei ohne Wiederöffnen eines geschlossenen Journals; Absturz in der Zeit wird wie jeder andere gerettet |
| 9.12.2026 | Kontaktampel nach Signal: 2-s-Fenster je Sekunde, schlecht = Spannweite < 200 µV oder Median der zweiten Differenz > 200 µV, Umschalten erst nach 3 gleichen Fenstern; Schwellen sind Schätzung, an echten Fahrten nachstellen [prüfen H3] | Hysterese gegen Flackern; langsamer Puls (40/min) bleibt gut |
| 9.12.2026 | Schreibfehler/Speicher voll halten die Aufzeichnung nicht an und werfen nicht in den Funk-Thread; Werte bleiben im Speicher und werden nachgeschrieben | Konzept §4: Aufzeichnung hat Vorrang |
| 9.12.2026 | Gurt-Anbindung als `StrapAdapter` mit Index relativ zum Aufzeichnungsbeginn (zeitbasiert); Wiederverbinden 1/2/4/8/15 s; Daten zwischen Abbruch und Wiederverbinden gelten als verloren | H10 speichert nichts selbst (Konzept §4); echter Adapter erst gegen die Doku und mit dem Gurt (H1, H4) |
