# Gerätetests T1 bis T3 am Karoo 3

Vertraulich, nur Lino. Die App ist kein Medizinprodukt. Alles hier läuft mit **Beispieldaten**; das sagt nichts
darüber, ob es mit dem Polar H10 klappt. Die Menüpunkte am Karoo sind **nicht am Gerät geprüft**: Heißen sie anders,
bitte aufschreiben.

Dauer: etwa 20 Minuten. Du brauchst: Karoo 3, USB-C-Datenkabel, den Mac, an dem die App gebaut wird.

## Einmal vorbereiten

1. Am Karoo: Einstellungen › Info (About) und siebenmal auf die Build-Nummer tippen. Danach in den
   Entwickleroptionen „USB-Debugging“ einschalten.
2. Karoo per USB an den Mac, die Frage am Karoo mit „Zulassen“ beantworten.
3. Am Mac im Projektordner:
   ```
   export JAVA_HOME=~/.gradle/jdks/eclipse_adoptium-25-aarch64-os_x.2/jdk-25.0.5+8/Contents/Home
   ~/Development/orchestrator/tools/sparsam ./gradlew :app:assembleDebug
   ~/Library/Android/sdk/platform-tools/adb devices
   ~/Library/Android/sdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
   Spätere Versionen vom selben Mac bauen, sonst lehnt der Karoo das Update ab (anderer Schlüssel).

**Bekanntes Risiko dieser Erstinstallation:** Laut Hammerhead-Forum kann die Update-Erkennung des Karoo klemmen,
wenn die erste Installation per `adb` kam (am Gerät noch nicht geprüft). Besser wäre die Erstinstallation über einen
Download-Link. Dafür müssten APK und `manifest.json` ohne Anmeldung abrufbar sein, also veröffentlicht: das passiert
nur mit deinem Ja, bisher liegt nichts öffentlich. Wenn du jetzt per `adb` installierst und später auf den Link
wechselst: **erst alle Aufzeichnungen exportieren**, dann App löschen und über den Link neu installieren. Beim Löschen
der App gehen die Aufzeichnungen auf dem Karoo verloren.

## Updates (sobald es eine Ablage gibt)

| Weg | Stand |
|---|---|
| Die App sucht selbst: Einstellungen › Version und Updates › Adresse der `manifest.json` eintragen | gebaut; meldet „Neue Version … verfügbar“ in der Liste und in den Einstellungen |
| Der Karoo sucht selbst (`MANIFEST_URL` im Paket): beim Bauen `-Pekg.manifestUrl=https://…/manifest.json` | vorbereitet, am Gerät nicht geprüft |
| Dateien für die Ablage erzeugen: `tools/manifest.sh https://…` (legt `build/release/` an, lädt nichts hoch) | gebaut |

Ohne eingetragene Adresse geht die App nie ins Netz.

## T1: Lässt sich die Erweiterung installieren?

| Schritt | Erwartet |
|---|---|
| `adb install` | „Success“ |
| App „EKG“ am Karoo öffnen | Hinweis „Kein Medizinprodukt“, nach „Verstanden“ „EKG-Gurt wählen“ |
| „Mit Beispieldaten prüfen“ | Kurve, nach etwa 10 s „Gut“ und „Herzschläge erkannt: etwa 12 in 10 s“ |
| Profil bearbeiten › Fahrtseite › Feld hinzufügen | „EKG“ steht zur Auswahl |

## T2: Passt das Feld, hell und dunkel?

1. Feld „EKG“ **klein** (volle Breite, ein Viertel hoch) auf eine Seite legen, auf einer zweiten Seite **groß**
   (halbe Höhe).
2. Fahrt starten (drinnen genügt), eine Minute laufen lassen.
3. Prüfen: REC-Zeit läuft, „Kontakt gut“, „gesichert vor … s“, Tasten **STOPP** und **Marker** ganz sichtbar, nichts
   abgeschnitten, Schrift lesbar. „Beispiel“ steht oben im Feld.
4. Einmal hell, einmal dunkel ansehen.
5. Vom Karoo ein Foto oder Bildschirmfoto jeder Größe machen.

Vergleichsbilder aus dem Emulator: `docs/boegen/1-feld-fahrt.png` und `2-feld-gross-und-stoerungen.png`.

## T3: Kommt ein Tippen im Feld an? (entscheidet die Bedienung)

Während der Fahrt, mit und ohne Handschuhe:

| Tippen auf | Erwartet |
|---|---|
| Marker | Markerzahl im großen Feld steigt |
| STOPP | „Wirklich stoppen? Noch 5 s.“; 5 s warten: läuft weiter |
| STOPP, dann „Ja, stoppen“ | „EKG gestoppt“ |
| Weiter aufzeichnen | REC läuft wieder |
| Kurve › | Vorschau, schließt sich nach 10 s |
| Rundentaste (keine Taste im Feld) | Markerzahl steigt |
| Auto-Pause (stehen bleiben) | „EKG läuft trotz Auto-Pause weiter“ |

Kommt kein Tippen an: nur das melden. Marker gehen dann über die Rundentaste, Start und Ende über die Fahrt.
Zählt die Rundentaste keinen Marker oder zählen automatische Runden mit: nach der Fahrt
`adb logcat -d -s EKG` schicken (dort steht der Auslöser jeder Runde).

## Danach

Fahrt beenden, App „EKG“ › Aufzeichnungen › Eintrag › „Per USB exportieren“. Am Mac liegen die Dateien im Ordner
`Documents/EKG` des Karoo (Android File Transfer oder `adb pull /sdcard/Documents/EKG`).

Bitte je Test: ging / ging nicht, bei „nicht“ ein Foto.
