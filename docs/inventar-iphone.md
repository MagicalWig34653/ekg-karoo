# Inventar iPhone-App (Auftrag f-930d45eb, Stand 18.12.2026)

Alle Bilder: iPhone-App „EKG“ im Simulator (iPhone 17e, 390 pt, iOS 27.3), erzeugt von `tools/ios-e2e.sh`.
Jedes Bild liegt hell unter `docs/bilder/iphone/hell/` und dunkel unter `docs/bilder/iphone/dunkel/` (gleicher Name).
Spalte Anhang „Brain“: ohne Todolino-Zugang auf die Karte, das Brain hängt an.

| Zustand/Ansicht (Hier prüfen: …) | Bild | Anhang |
|---|---|---|
| Erfolg: Export fertig. Hier prüfen: vier Dateien mit Größe, „Teilen“ | docs/bilder/iphone/hell/08-exportiert.png | 936EC2C2-B0C9-4FB5-BAA7-891FF2F16E76 |
| Erfolg dunkel | docs/bilder/iphone/dunkel/08-exportiert.png | 79BEC4FB-34A0-474C-959D-161A790C345A |
| Erster Start. Hier prüfen: Hinweis „Kein Medizinprodukt“ | docs/bilder/iphone/hell/01-hinweis.png | 018C87BB-3BDB-4AE6-80B5-15C2AF6CDD17 |
| Aufnahme bereit. Hier prüfen: Gurt, Kurve, Kontakt, Startknopf | docs/bilder/iphone/hell/02-aufnahme-bereit.png | D74D73B5-C43E-419B-8A6F-31F9E2B7CE8E |
| Aufzeichnung läuft. Hier prüfen: Dauer, Kurve, Marker und STOPP unten fest | docs/bilder/iphone/dunkel/03-aufnahme-laeuft.png | B15F1B78-14E8-4DAF-8731-4C10CA85D8A4 |
| STOPP einmal getippt. Hier prüfen: Rückfrage | docs/bilder/iphone/hell/04-stopp-bestaetigen.png | 77D0011C-2738-4CE5-B3BB-0F2368F030E5 |
| Gestoppt. Hier prüfen: „Weiter aufzeichnen“ oder „Fertig“ | docs/bilder/iphone/hell/05-gestoppt.png | 18C2E1AF-A030-48C2-80B2-6D57367EE3CC |
| Liste. Hier prüfen: Datum, Dauer, Marker, Zustand | docs/bilder/iphone/hell/06-liste.png | 56C5A596-41E5-4C64-AFD0-FB036EBD2263 |
| Aufzeichnung ansehen. Hier prüfen: EKG-Ausschnitt, Marker, Werte | docs/bilder/iphone/dunkel/07-detail.png | F9CF0A62-79FA-4B18-86B6-D184AD477B14 |
| Löschfrage. Hier prüfen: Folge genannt, „Abbrechen“ sichtbar | docs/bilder/iphone/hell/09-loeschen.png | 6BCFCA6C-D319-4631-87D1-5F963EC481CA |
| Fehler: Gurt weg. Hier prüfen: rote Meldung, Aufzeichnung läuft weiter | docs/bilder/iphone/hell/10-gurt-weg.png | 68242DCE-AED6-4CF3-9480-F3A2EAB7EA97 |
| Teilweise: Lücke im EKG. Hier prüfen: Signal, dann markierte Lücke | docs/bilder/iphone/hell/11-detail-luecke.png | F6999E48-90C3-4DEF-BB7E-43535643F810 |
| Abgebrochen und gerettet. Hier prüfen: „wiederhergestellt, Ende fehlt“ | docs/bilder/iphone/hell/12-liste-wiederhergestellt.png | AD6BD6F9-B16A-4971-B731-F56F561F6258 |
| Läuft gerade. Hier prüfen: Export und Löschen gesperrt, mit Grund | docs/bilder/iphone/hell/13-detail-laeuft.png | 23CAA1D7-F816-46EA-BBA3-4481209FDADA |
| Laden: Export läuft. Hier prüfen: Hinweis, Löschen gesperrt | docs/bilder/iphone/hell/14-export-laeuft.png | C1564DAB-A770-465F-9427-6D3D5EBEDC96 |
| Fehler: Export gescheitert. Hier prüfen: was passiert ist, neuer Versuch | docs/bilder/iphone/hell/15-export-gescheitert.png | 39A9374D-D275-4A41-8F93-2933FDBE4E57 |
| Leer: keine Aufzeichnung. Hier prüfen: erster Schritt als Knopf | docs/bilder/iphone/hell/16-liste-leer.png | 69F34140-B2CA-4ACB-997F-5E781FBD4916 |
| Fehler: Bluetooth aus (vorgetäuscht) | docs/bilder/iphone/hell/17-bluetooth-aus.png | 96230270-5C7C-4910-8C40-8A7EE7CF821C |
| Ohne Recht: Bluetooth verboten (vorgetäuscht) | docs/bilder/iphone/hell/18-bluetooth-verboten.png | B051921C-0D5F-46E3-8DF8-60CBDC81BC13 |
| Laden: Gurtsuche (vorgetäuscht) | docs/bilder/iphone/hell/19-suche.png | 75FACB0D-F755-4137-BEC2-49E36297CFA5 |
| Leer: kein Gurt gefunden (vorgetäuscht) | docs/bilder/iphone/hell/20-kein-gurt.png | EACE7E7E-BD53-4CEB-B914-41CCB316C174 |
| Gurt gefunden (Eintrag vorgetäuscht) | docs/bilder/iphone/hell/21-gurt-gefunden.png | 8589D165-6EE0-4CDF-A7F0-215DB3E30603 |
| Gewählter H10 nicht da. Hier prüfen: Hinweis, was zu tun ist | docs/bilder/iphone/dunkel/22-h10-nicht-da.png | 8EDB078D-7279-404B-803B-B0B9144C9373 |
| Beispiel-EKG aus Forschungsdaten gewählt | docs/bilder/iphone/hell/23-forschungs-ekg.png | 2562CDB1-D92F-42AC-98B7-13D4AA944F2D |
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
