# EKG für den Karoo

Erweiterung für den Fahrradcomputer **Hammerhead Karoo 3**, die während der Fahrt das EKG eines Brustgurts **Polar H10**
aufzeichnet. Das EKG-Feld auf der Fahrtseite zeigt, ob der Gurt gut sitzt und ob gespeichert wird. Nach der Fahrt lässt
sich die Aufzeichnung wie ein Papierstreifen durchblättern und per USB exportieren.

> **Kein Medizinprodukt.** Die App stellt keine Diagnose, wertet nichts aus und ersetzt keine ärztliche Untersuchung.
> Bei Beschwerden (Brustschmerz, Atemnot, Schwindel, Herzstolpern) Fahrt abbrechen und zum Arzt, im Notfall 112.

<table><tr>
<td><img src="docs/images/field.png" width="240" alt="EKG-Feld in der Fahrt: Zeit, Kontakt gut, alle 5 Sekunden gesichert, Papierstreifen mit Marker, Tasten STOPP und Marker"><br>Das Feld in der Fahrt, hier mit eingeschalteter Kurve</td>
<td><img src="docs/images/list.png" width="240" alt="Liste der Aufzeichnungen, jede als abgerissener Papierstreifen"><br>Die Aufzeichnungen</td>
<td><img src="docs/images/detail.png" width="240" alt="Eine Aufzeichnung: sechs Sekunden EKG, darunter die ganze Fahrt im Überblick"><br>Durchblättern am Karoo</td>
</tr></table>

Alle Bilder zeigen Beispieldaten.

## Was sie kann

- **Aufzeichnen mit der Fahrt**: beginnt und endet von selbst, sobald ein Gurt gewählt ist, auf Wunsch auch von Hand.
  Auto-Pause hält nie an.
- **Sparsam ohne Gurt**: Bleibt der Gurt länger als zwei Minuten weg, wartet die App im Sparbetrieb auf ihn. Ist
  zusätzlich die Fahrt 30 Minuten lang pausiert, ruht die Suche ganz; beim Weiterfahren geht es von selbst weiter.
- **Alle 5 Sekunden gesichert**: Nach einem Absturz fehlen höchstens die letzten Sekunden.
- **Marker** über das Feld, die Rundentaste oder eine Controller-Taste.
- **Ehrliche Lücken**: Fällt der Gurt aus, bleibt der Streifen leer. Es wird nichts erfunden und nichts geglättet.
- **Export** als EDF+ und CSV mit Prüfsummen nach `Documents/EKG`.
- **Ans iPhone übertragen** ohne Kabel, einzeln oder von selbst (siehe unten).
- **Zeichnet nur, was sich ändert**: Bei dunklem Bildschirm wird nur aufgezeichnet. Die laufende Kurve im großen Feld ist
  ab Werk aus und lässt sich in den Einstellungen einschalten.

Geprüft ist die App im Emulator mit einem nachgespielten H10 (`tools/e2e.sh`).

Die Daten bleiben auf dem Karoo, bis du sie selbst exportierst, ans iPhone überträgst oder löschst. Ins Internet geht die App
nur für die Frage nach einer neuen Version bei GitHub (abschaltbar); dabei wird nichts über dich oder dein EKG gesendet.

## Installieren

1. `ekg.apk` aus dem [neuesten Release](https://github.com/MagicalWig34653/ekg-karoo/releases/latest) laden.
2. Per USB auf den Karoo bringen: am Karoo die Entwickleroptionen und USB-Debugging einschalten, dann `adb install ekg.apk`.
3. App „EKG“ öffnen, Hinweis lesen, Bluetooth erlauben, Gurt wählen und den Kontakt prüfen. Bluetooth fordert die App selbst beim
   Karoo an.
4. Auf einer Fahrtseite das Feld **EKG** hinzufügen: volle Breite, ein Viertel oder die halbe Höhe.

Die SHA-256-Summe jeder Datei steht in `SHA256SUMS` beim Release. Neue Versionen meldet die App in der Liste und in den
Einstellungen.

**Ohne Gurt ausprobieren:** Auf der Seite „Gurt“ gibt es zwei nachgespielte Signale. Aufgezeichnet werden sie nur mit „Starten“ und
tragen überall den Stempel **BEISPIELDATEN**.

## Ans iPhone übertragen

Gegenstück ist [EKG für iPhone](https://github.com/MagicalWig34653/ekg-ios), noch in der Testphase. Beide Geräte müssen im selben
WLAN sein, unterwegs reicht der Persönliche Hotspot des iPhones.

- **Alle, von selbst:** einmal unter „Einstellungen“ auf „iPhone koppeln“ tippen und den QR-Code am iPhone scannen. Danach holt das
  iPhone neue Aufzeichnungen, sobald beide Apps offen sind.
- **Nur eine:** die Aufzeichnung öffnen, auf „Ans iPhone übertragen“ tippen und den QR-Code scannen. Er gilt fünf Minuten und nur für
  diese eine.

Übertragen wird verschlüsselt (TLS 1.3) und direkt von Gerät zu Gerät. Erreichbar ist der Karoo nur, solange EKG dort offen ist und
nichts aufgezeichnet wird; ohne QR-Code oder Kopplung bekommt niemand etwas. Auf dem Karoo bleibt jede Aufzeichnung, bis du sie löschst.

## Dateien holen

Exportierte Aufzeichnungen liegen auf dem Karoo in `Documents/EKG`. Karoo entsperren und per USB-C an den Rechner stecken:

- **Windows und Linux**: den Ordner `Documents/EKG` im Dateimanager kopieren. Erscheint der Karoo dort nicht, geht es wie
  am Mac.
- **Mac**: Der Finder zeigt Android-Geräte nicht an. Mit eingeschaltetem USB-Debugging holt `adb pull /sdcard/Documents/EKG`
  den Ordner.

| Datei | Inhalt |
|---|---|
| `.edf` | EDF+ für EKG-Programme, Marker und Lücken als Anmerkungen |
| `.csv` | jeder gemessene Wert: laufende Nummer, Sekunden seit dem Start, Mikrovolt |
| `.ereignisse.csv` | Marker und Lücken |
| `.sha256` | Prüfsummen der drei Dateien |

Alle Zeiten folgen der Uhr der Aufzeichnung, auch wenn der Gurt etwas schneller oder langsamer misst als die 130 Werte pro
Sekunde, die er angibt.

## Selbst bauen

Gebraucht werden JDK 25, das Android-SDK (Plattform 35) und eine GitHub-Anmeldung mit dem Recht `read:packages`, denn
[karoo-ext](https://github.com/hammerheadnav/karoo-ext) liegt auf GitHub Packages: entweder `GITHUB_TOKEN` setzen oder
`gh auth login` benutzen.

```
./gradlew :core:test          # Kern: Aufzeichnung, Rettung, H10-Protokoll, Export
./gradlew :transfer:test      # Übertragen: Protokoll, Kopplung, Abbrüche, falsche Gegenstellen
./gradlew :app:testDebugUnitTest # Bluetooth beim Karoo anfordern und zurückgeben
./gradlew :app:assembleDebug  # App zum Ausprobieren
tools/avd.sh                  # einmalig: Emulator in der Größe des Karoo 3 anlegen
tools/e2e.sh                  # die ganze App im Emulator, hell und dunkel
```

`core` und `transfer` sind reines Kotlin ohne Android, `app` ist die Karoo-Erweiterung. Bei jedem Pull Request laufen alle Tests auf GitHub. Ein
Versions-Tag (`v0.5`) testet, baut und signiert die APK und veröffentlicht sie als Release.

## In English

A Hammerhead Karoo 3 extension that records the ECG of a Polar H10 chest strap during a ride, shows contact and storage
state in a data field, and exports EDF+ and CSV. Not a medical device, no diagnosis, no analysis. The user interface is
German, the code is English.

## Lizenz und Quellen

- Die App steht unter der [GNU Affero General Public License 3](LICENSE).
- Schrift [B612](https://github.com/polarsys/b612): SIL Open Font License 1.1,
  [Lizenztext](app/src/main/assets/licenses/B612-OFL.txt).
- Forschungs-EKG in den Beispieldaten: Ausschnitt aus Aufnahme 100 der MIT-BIH Arrhythmia Database (PhysioNet),
  ODC-By 1.0; Quelle und Zitat in [SOURCE.md](core/src/main/resources/ekg/SOURCE.md).
- [karoo-ext](https://github.com/hammerheadnav/karoo-ext) von SRAM/Hammerhead: Apache-Lizenz 2.0.
- [ZXing](https://github.com/zxing/zxing) zeichnet den QR-Code: Apache-Lizenz 2.0.

Polar, H10, Hammerhead und Karoo sind Marken ihrer Inhaber. Dieses Projekt gehört nicht zu ihnen.
