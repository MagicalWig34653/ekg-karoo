# Entscheidungen

| Datum | Entscheidung | Grund |
|---|---|---|
| 26.12.2026 | Die App fordert Bluetooth selbst beim Karoo an (`RequestBluetooth`), auch ohne laufende Erweiterung, und gibt es zurück, wenn weder Gurtseite noch Gurtverbindung es brauchen | Die App meldete am Gerät „Bluetooth ist aus“; dass die fehlende Anforderung die Ursache ist, ist vermutet, noch nicht am Karoo belegt |
| 26.12.2026 | Ruht die Suche (Fahrt pausiert, Gurt fehlt), wird Bluetooth ebenfalls zurückgegeben | Nichts sucht in dieser Zeit; Akku |
| 26.12.2026 | Reihenfolge: erst Android-Recht, dann Anforderung beim Karoo, dann Zustand; die Gurtseite fragt das Recht einmal von selbst | Meldete der Karoo Bluetooth als aus, erschien die Abfrage nie |
| 26.12.2026 | Bleibt Bluetooth aus, wird während einer Aufzeichnung alle 30 s neu gefragt, die Seite wartet 8 s, bevor sie „Bluetooth ist aus“ sagt | Ein verlorener Wunsch soll keine ganze Fahrt kosten |
| 27.12.2026 | Einstellungen, gekoppelt: unter „steht noch aus“ steht nur, wann die Aufzeichnung kommt; dass am iPhone Gelöschtes nicht noch einmal kommt, sagt der Karoo nicht | angenommener Entwurf 18 der Übertragung; der Satz kam erst nach Linos Ja dazu (Karte C9E151C1) |
| 27.12.2026 | Nach dem Koppeln bleibt der Server, über den der QR-Code lief, für das gekoppelte iPhone offen (gleicher Port, kein Neustart); der Code darin ist danach wertlos | Das iPhone verbindet sich sofort neu und traf beim Neustart in die Lücke |
| 27.12.2026 | War der gemerkte Port beim Öffnen belegt, merkt sich der Karoo den neuen | Sonst sucht das iPhone jedes Mal wieder am falschen Port |
| 27.12.2026 | Geht eine Kopplung ohne Zutun am Karoo verloren (iPhone meldet sie ab, Schlüssel weg), steht der Grund bis zum nächsten Koppeln in den Einstellungen; kam ein iPhone nicht durch, sagt das die Seite „Code abgelaufen“ | Fehler am echten Gerät ließ sich nicht erkennen: die Kopplung verschwand still |
| 28.12.2026 | Liest der Karoo den gespeicherten Schlüssel nicht (Fehler im Schlüsselspeicher), bleibt die Kopplung bestehen; die Einstellungen sagen „iPhone nicht erreichbar“ mit nächstem Schritt, neuer Versuch beim nächsten Öffnen der App | Vorher stand dort weiter „gekoppelt“, und am Gerät war nichts zu erkennen; löschen würde eine Kopplung kosten, die vielleicht nur kurz gestört ist |
