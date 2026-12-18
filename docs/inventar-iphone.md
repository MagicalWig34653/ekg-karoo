# Inventar iPhone-App (Auftrag f-930d45eb, Stand 18.12.2026)

Alle Bilder: iPhone-App „EKG“ im Simulator (iPhone 17e, 390 pt, iOS 27.3), erzeugt von `tools/ios-e2e.sh`.
Jedes Bild liegt hell unter `docs/bilder/iphone/hell/` und dunkel unter `docs/bilder/iphone/dunkel/` (gleicher Name).
Spalte Anhang „Brain“: ohne Todolino-Zugang auf die Karte, das Brain hängt an.

| Zustand/Ansicht (Hier prüfen: …) | Bild | Anhang |
|---|---|---|
| Erfolg: Export fertig. Hier prüfen: vier Dateien mit Größe, „Teilen“ | docs/bilder/iphone/hell/08-exportiert.png | Brain |
| Erfolg dunkel | docs/bilder/iphone/dunkel/08-exportiert.png | Brain |
| Erster Start. Hier prüfen: Hinweis „Kein Medizinprodukt“ | docs/bilder/iphone/hell/01-hinweis.png | Brain |
| Aufnahme bereit. Hier prüfen: Gurt, Kurve, Kontakt, Startknopf | docs/bilder/iphone/hell/02-aufnahme-bereit.png | Brain |
| Aufzeichnung läuft. Hier prüfen: Dauer, Kurve, Marker und STOPP unten fest | docs/bilder/iphone/dunkel/03-aufnahme-laeuft.png | Brain |
| STOPP einmal getippt. Hier prüfen: Rückfrage | docs/bilder/iphone/hell/04-stopp-bestaetigen.png | Brain |
| Gestoppt. Hier prüfen: „Weiter aufzeichnen“ oder „Fertig“ | docs/bilder/iphone/hell/05-gestoppt.png | Brain |
| Liste. Hier prüfen: Datum, Dauer, Marker, Zustand | docs/bilder/iphone/hell/06-liste.png | Brain |
| Aufzeichnung ansehen. Hier prüfen: EKG-Ausschnitt, Marker, Werte | docs/bilder/iphone/dunkel/07-detail.png | Brain |
| Löschfrage. Hier prüfen: Folge genannt, „Abbrechen“ sichtbar | docs/bilder/iphone/hell/09-loeschen.png | Brain |
| Fehler: Gurt weg. Hier prüfen: rote Meldung, Aufzeichnung läuft weiter | docs/bilder/iphone/hell/10-gurt-weg.png | Brain |
| Teilweise: Lücke im EKG. Hier prüfen: Signal, dann markierte Lücke | docs/bilder/iphone/hell/11-detail-luecke.png | Brain |
| Abgebrochen und gerettet. Hier prüfen: „wiederhergestellt, Ende fehlt“ | docs/bilder/iphone/hell/12-liste-wiederhergestellt.png | Brain |
| Läuft gerade. Hier prüfen: Export und Löschen gesperrt, mit Grund | docs/bilder/iphone/hell/13-detail-laeuft.png | Brain |
| Laden: Export läuft. Hier prüfen: Hinweis, Löschen gesperrt | docs/bilder/iphone/hell/14-export-laeuft.png | Brain |
| Fehler: Export gescheitert. Hier prüfen: was passiert ist, neuer Versuch | docs/bilder/iphone/hell/15-export-gescheitert.png | Brain |
| Leer: keine Aufzeichnung. Hier prüfen: erster Schritt als Knopf | docs/bilder/iphone/hell/16-liste-leer.png | Brain |
| Fehler: Bluetooth aus (vorgetäuscht) | docs/bilder/iphone/hell/17-bluetooth-aus.png | Brain |
| Ohne Recht: Bluetooth verboten (vorgetäuscht) | docs/bilder/iphone/hell/18-bluetooth-verboten.png | Brain |
| Laden: Gurtsuche (vorgetäuscht) | docs/bilder/iphone/hell/19-suche.png | Brain |
| Leer: kein Gurt gefunden (vorgetäuscht) | docs/bilder/iphone/hell/20-kein-gurt.png | Brain |
| Gurt gefunden (Eintrag vorgetäuscht) | docs/bilder/iphone/hell/21-gurt-gefunden.png | Brain |
| Gewählter H10 nicht da. Hier prüfen: Hinweis, was zu tun ist | docs/bilder/iphone/dunkel/22-h10-nicht-da.png | Brain |
| Beispiel-EKG aus Forschungsdaten gewählt | docs/bilder/iphone/hell/23-forschungs-ekg.png | Brain |
| Querformat | entfällt: die App ist fest im Hochformat | entfällt |
| Größe 1280 px / iPad | entfällt: nur iPhone verlangt | entfällt |

| Kriterium | Beleg |
|---|---|
| 1 | `ios/` und `ios/EKGUITests/E2ETests.swift`: 5 Abläufe grün mit nachgespielten H10-Paketen (aufzeichnen, Liste, Export mit geprüfter Prüfsumme und EDF-Kopf); Lauf `tools/ios-e2e.sh`; Commit `3d37a3b` auf `t3/apple-app-cdd3701b` (gepusht), App ab `90c1724` |
| 2 | Bilder hell und dunkel in `docs/bilder/iphone/` (Tabelle oben); Selbstabnahme unten; das Urteil des unabhängigen Abnahme-Agenten steht aus, ihn startet das Brain |

## Selbstabnahme (Soll/Ist)

- **Polar H10 verbinden:** teilweise: Suche, Auswahl, Verbinden und Paketweg gebaut; am echten Gurt und echten iPhone nicht geprüft (Beleg: 17 bis 22)
- **EKG aufzeichnen:** erfüllt mit nachgespielten Paketen; Hintergrund mit Bildschirm aus nicht geprüft (Beleg: 03, 10, 12)
- **EKG anzeigen:** erfüllt (live und gespeichert) (Beleg: 02, 03, 07, 11)
- **Liste:** erfüllt (Beleg: 06, 12, 16)
- **Export:** erfüllt (EDF+, CSV, Ereignisse, SHA-256; Dateien-App und Teilen) (Beleg: 08, 14, 15)
- **Mit nachgespielten Daten testen:** erfüllt (Beleg: `tools/ios-e2e.sh`)
- **Hell und dunkel:** erfüllt; der Test prüft je Bild, ob es wirklich hell oder dunkel ist (Beleg: alle)
- **Nichts veröffentlichen:** erfüllt: nur Push ins private `origin`, kein `manifest.json`, kein App-Store-Connect-Eintrag

Kontrast (berechnet aus den Farbwerten): kleinster Wert 5,0 : 1 („STOPP“ auf grauem Knopf, hell). Tippflächen mindestens 44 pt.
Nicht geprüft: größte Schriftstufen, VoiceOver.
