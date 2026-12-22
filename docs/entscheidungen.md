# Entscheidungen EKG Karoo (vertraulich, nur Lino; Repo mit privatem Remote)

Grundlage: `~/Development/orchestrator/runtime/ekg-konzept/` (konzept-kurz.md gilt bei Widerspruch). Widerspruch zu dortigen Entscheidungen: keiner.

| Datum | Entscheidung | Grund |
|---|---|---|
| 9.12.2026 | Kern (`:core`) ist reines Kotlin/JVM ohne Android und ohne karoo-ext; die Karoo-Erweiterung (`:app`) kommt später obendrauf | Journal, Simulator und Absturztest laufen so in Sekunden am Mac; `karoo-ext` liegt auf GitHub Packages (401 ohne Token) |
| 9.12.2026 | Journal-Format v1: Kopf (19 Byte, CRC), Blöcke Typ/Länge/Nutzlast/CRC32; Werte i16 in µV; Lücke = Indexsprung, kein Füllwert | Konzept §4 „nie Werte erfinden“; Format steht in `Journal.kt` |
| 9.12.2026 | Jeder Block: ein Schreibaufruf, danach `fsync`; Marker sofort, nicht erst mit dem Block | höchstens die letzten 5 s gehen bei Absturz verloren |
| 9.12.2026 | Rettung schneidet hinter dem letzten heilen Block ab und schließt mit Grund RECOVERED; kaputte Stelle mitten in der Datei verwirft alles dahinter | Anhängen kennt keine Reparatur; Kopf kaputt → Fehler statt Raten |
| 9.12.2026 | Simulator: eigener synthetischer Generator, deterministisch aus (Startwert, Index); MIT-BIH erst später mit Quellenangabe (seit 16.12. dabei, siehe unten) | Konzept §7; Tests brauchen reproduzierbare Folgen und Aussetzer ohne Folgefehler |
| 9.12.2026 | Absturztest mit echtem Kind-Prozess und `destroyForcibly` (SIGKILL), nicht nur abgeschnittene Dateien | Auftrag: Absturz mitten in der Aufzeichnung ergibt heile Datei |
| 9.12.2026 | Auto-Pause hält nie an; `stopOnManualPause` ab Werk aus (im `Recorder`) | Konzept §2 |
| 9.12.2026 | Build: Gradle 9.9.1 (lokal vorhanden), JDK 25 (Gradle-JDK), Ziel JVM 17 | Android-Modul braucht später 17 |
| 9.12.2026 | EDF+C statt EDF+D; Lücken = Digitalwert −32768 plus Anmerkung „Luecke“ (Beginn, Dauer); echter Wert −32768 wird −32767; Zeiten UTC; CSV nur echte Werte, Marker/Lücken in `.ereignisse.csv`; Prüfsumme SHA-256 im sha256sum-Format | EDF+D kann Lücken nicht auf Sample-Genauigkeit; nichts erfinden, aber jeder Leser sieht die Lücke |
| 9.12.2026 | STOPP: Journal bleibt in den 5 Minuten „Weiter aufzeichnen“ offen (Ende-Block erst nach Ablauf, Fahrtende oder Beenden); erstes Tippen verfällt nach 5 s | gleiche Datei ohne Wiederöffnen eines geschlossenen Journals; Absturz in der Zeit wird wie jeder andere gerettet |
| 9.12.2026 | Kontaktampel nach Signal: 2-s-Fenster je Sekunde, schlecht = Spannweite < 200 µV oder Median der zweiten Differenz > 200 µV, Umschalten erst nach 3 gleichen Fenstern; Schwellen sind Schätzung, an echten Fahrten nachstellen [prüfen H3] | Hysterese gegen Flackern; langsamer Puls (40/min) bleibt gut |
| 9.12.2026 | Schreibfehler/Speicher voll halten die Aufzeichnung nicht an und werfen nicht in den Funk-Thread; Werte bleiben im Speicher und werden nachgeschrieben | Konzept §4: Aufzeichnung hat Vorrang |
| 9.12.2026 | Gurt-Anbindung als `StrapAdapter` mit Index relativ zum Aufzeichnungsbeginn (zeitbasiert); Wiederverbinden 1/2/4/8/15 s; Daten zwischen Abbruch und Wiederverbinden gelten als verloren | H10 speichert nichts selbst (Konzept §4); echter Adapter erst gegen die Doku und mit dem Gurt (H1, H4) |
| 16.12.2026 | karoo-ext 1.1.10 über GitHub Packages; der Build holt den Zugang aus `gh auth token` (oder `GITHUB_TOKEN`), nichts im Repo | Lino, Frage E74CE52E: gh-Anmeldung nur zum Laden dieser Bibliothek |
| 16.12.2026 | Feld als `RemoteViews` aus XML, Seiten als Views im Code; keine Compose/Glance-Abhängigkeit | wenig Code, Farben folgen hell/dunkel über Ressourcen; `View` ist in RemoteViews verboten |
| 16.12.2026 | Feldzustände und Texte entstehen in `:core` (`EkgEngine.field()`), `:app` zeichnet nur | in Sekunden am Mac testbar |
| 16.12.2026 | minSdk 30, targetSdk 31 (Karoo 3, Android 12); Export nach `Documents/EKG` | per USB erreichbar ohne Zusatzrecht |
| 16.12.2026 | Ohne gewählten H10 kommen Beispieldaten; überall beschriftet, Gurtname liegt neben jeder Aufzeichnung (`.journal.strap`), Dateiname endet auf `_Beispiel` | T1 bis T3 gehen ohne Gurt, Verwechslung ausgeschlossen halten |
| 16.12.2026 | H10 direkt über Android-BLE nach Polar-PMD-Doku, ohne Polar-SDK | kein weiteres Paket; am Gurt ungeprüft (H1, H4) |
| 16.12.2026 | Rundentaste: jede Runde außer erkennbar automatischen (Strecke, Zeit, Ort …) ist ein Marker | Auslöser-Werte sind nicht dokumentiert; am Gerät prüfen (T8) |
| 16.12.2026 | Kein CI: Tests laufen lokal (`:core:test`, `tools/e2e.sh`) | CI bräuchte ein Token-Secret für karoo-ext und einen Emulator |
| 16.12.2026 | Update-Erkennung doppelt: `MANIFEST_URL` im Paket (nur wenn beim Bauen gesetzt) und eigene Prüfung in der App mit einstellbarer Adresse (höchstens alle 6 h, nur lesender Abruf). Installiert wird über den Karoo, die App lädt keine APK. Ab Werk keine Adresse | Lino 13.12. „Neu in Stufe 1“; Kommentar D4F18CC7: nichts veröffentlichen ohne Ja, Adresse einstellbar |
| 16.12.2026 | Gurt-Akku über den Bluetooth-Standarddienst 0x180F (einmal je Verbindung); ohne Wert „unbekannt“, bei Funkverlust „unbekannt (zuletzt …)“; Beispieldaten melden feste 87 % | Konzept §2; nie Werte erfinden, Beispiel ist beschriftet; am H10 ungeprüft (H2) |
| 16.12.2026 | MIT-BIH: 60-s-Ausschnitt von Aufnahme 100 liegt im Repo (ODC-By, `core/src/jvmMain/resources/ekg/QUELLE.md`) und ist als zweite Beispielquelle auf der Gurtseite wählbar | Auftrag „Simulator: eigener Generator, MIT-BIH mit Quellenangabe“ |
| 16.12.2026 | Die Sache heißt überall „Gurt“, nicht „Sensor“ | ein Name je Ding (Abnahme f-6edaa6fb) |
| 18.12.2026 | iPhone-App nimmt selbst vom H10 auf (nicht nur Empfänger der Karoo-Dateien, wie im Konzept Stufe 2/3) | Linos Review vom 18.12. ist die neuere Vorgabe: H10 verbinden, aufzeichnen, anzeigen, Liste, Export |
| 18.12.2026 | `:core` ist Kotlin Multiplatform (jvm, iosArm64, iosSimulatorArm64); die iPhone-App (SwiftUI, Repo `ekg-ios`) benutzt denselben Kern, keine Swift-Nachbauten von Journal, Export, Ablauf oder H10-Format | eine Lösung für Karoo und iPhone, Dateien sind identisch; Android behält `java.io.File` (typealias) |
| 18.12.2026 | H10-Zustand und Pakete liegen in `H10Strap` (Kern); Android und iOS liefern nur die Funkseite (`H10Radio`). Beispieldaten auf dem iPhone laufen als PMD-Pakete durch denselben Weg (`ReplayH10`) | der Simulator hat kein Bluetooth; so prüft der E2E den echten Paketweg |
| 18.12.2026 | iPhone: Aufnahme immer von Hand; STOPP zweimal, dann 5 Minuten „Weiter aufzeichnen“ oder sofort „Fertig“ | ohne Fahrtzustand gibt es keinen anderen Auslöser; ohne „Fertig“ müsste man vor dem Export 5 Minuten warten |
| 18.12.2026 | iPhone: Journale in Application Support, vom iCloud-Backup ausgenommen; Exporte im Dokumente-Ordner (Dateien-App, „EKG“), dazu „Teilen“; kein Netzverkehr in der App | Gesundheitsdaten bleiben auf dem Gerät, bis man sie selbst weitergibt |
| 18.12.2026 | Xcode-Projekt aus `ekg-ios:ios/project.yml` (XcodeGen), nicht eingecheckt; der Kern wird in einer Bauphase von Gradle gebaut. Bundle-ID `de.linolaske.ekg`, noch ohne Eintrag in App Store Connect | wie bei den anderen Apps; Veröffentlichen erst, wenn beide Apps laufen |
| 20.12.2026 | iPhone-App in eigenem privaten Repo `MagicalWig34653/ekg-ios` (Verlauf mitgenommen); Kern, Dateiformat und Testdaten bleiben nur hier, `ekg-ios` bindet dieses Repo als Submodul `karoo/` auf festen Commit ein | Lino 18.12., Karte 8054A7EA; keine zweite Pflege |
| 20.12.2026 | Von `ekg-ios` eingebundene Commits nie verwerfen: diesen Branch nur mit Merge-Commit nach `main` bringen (kein Squash/Rebase) | sonst zeigt das Submodul ins Leere |
| 22.12.2026 | Kommentare der iPhone-App in `ekg-ios` auf Englisch (`7fdfd41`); Nutzertexte bleiben deutsch | Karte „Code nur Englisch“, Abnahme f-c12d685c B2 |
| 22.12.2026 | CI von `ekg-ios` liest `ekg-karoo` über einen nur lesenden Deploy-Key (Secret `KAROO_DEPLOY_KEY`, Variable `KAROO_KEY_SET`); Einrichtung steht in `ekg-ios/README.md`, bis dahin werden die Jobs übersprungen | Linos Ja (Frage EF865508); der Auto-Modus blockiert die Einrichtung durch Agenten, muss Lino ausführen |
| 22.12.2026 | Fehlermeldungen der E2E-Tests in `ekg-ios` auf Englisch (eff3078); die geprüften App-Texte bleiben deutsch | Abnahme f-c12d685c, Nachforderung 2 |
