package de.ekgkaroo

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Log
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import ekg.core.ContactState
import ekg.core.ExportException
import ekg.core.ExportResult
import ekg.core.Exporter
import ekg.core.Format
import ekg.core.MarkerSource
import ekg.core.RecordingState
import ekg.core.RecordingSummary
import ekg.core.StartMode
import ekg.core.countBeats
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

private const val NOT_MEDICAL = "Kein Medizinprodukt. Keine Diagnose, kein Ersatz für ärztliche Untersuchung. Bei Beschwerden zum Arzt."

class MainActivity : Activity() {
    private val app get() = application as App
    private val engine get() = app.engine
    private val handler = Handler(Looper.getMainLooper())
    private var screen = "list"
    private var detailId: String? = null
    private var dialog: Dialog? = null
    private var live: (() -> Unit)? = null
    private var previewUntil = 0L
    private val found = LinkedHashMap<String, String>() // Adresse -> Name
    private var scanUntil = 0L

    private val ticker = object : Runnable {
        override fun run() {
            live?.invoke()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        screen = intent.getStringExtra("screen") ?: state?.getString("screen") ?: "list"
        detailId = state?.getString("detail")
        if (screen == "preview") previewUntil = System.currentTimeMillis() + 10_000
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("screen")?.let { open(it) }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("screen", screen)
        out.putString("detail", detailId)
    }

    override fun onResume() {
        super.onResume()
        show()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        stopScan()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            "detail", "exported", "export_error" -> open("list")
            "contact" -> open("sensor")
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun open(next: String) {
        stopScan()
        screen = next
        if (next == "preview") previewUntil = System.currentTimeMillis() + 10_000
        show()
    }

    /** Seite neu aufbauen: Inhalt oben scrollbar, unten die drei Reiter. */
    private fun show() {
        dialog?.dismiss(); dialog = null
        live = null
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(10)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)) }
        root.addView(ScrollView(this).apply { addView(page) }, LinearLayout.LayoutParams(-1, 0, 1f))
        if (!app.prefs.noticeAccepted) {
            page.notice()
        } else {
            when (screen) {
                "detail" -> page.detail()
                "exported" -> page.list() // ohne Ergebnis (z. B. nach Neustart) zurück zur Liste
                "sensor" -> page.sensor()
                "contact" -> page.contact()
                "settings" -> page.settings()
                "preview" -> page.preview()
                else -> page.list()
            }
            if (screen != "preview") root.addView(tabs())
        }
        setContentView(root)
    }

    private fun tabs() = LinearLayout(this).apply {
        setBackgroundColor(getColor(R.color.card))
        val active = when (screen) { "sensor", "contact" -> "sensor"; "settings" -> "settings"; else -> "list" }
        for ((key, label) in listOf("sensor" to "Sensor", "list" to "Aufzeichnungen", "settings" to "Einstellungen")) {
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setTextColor(getColor(if (key == active) R.color.primary else R.color.muted))
                if (key == active) typeface = android.graphics.Typeface.DEFAULT_BOLD
                minHeight = dp(44)
                setOnClickListener { open(key) }
            }, LinearLayout.LayoutParams(0, -2, if (key == "list") 1.3f else 1f))
        }
    }

    // --- Erster Start ---

    private fun LinearLayout.notice() {
        text("Kein Medizinprodukt", 20f, bold = true, top = 8)
        card {
            text("Diese App zeichnet das EKG deines Brustgurts auf. Sie stellt keine Diagnose und ersetzt keine ärztliche Untersuchung.")
            text("Bei Beschwerden (Brustschmerz, Atemnot, Schwindel, Herzstolpern) Fahrt abbrechen und zum Arzt, im Notfall 112.", bold = true, top = 8)
            text("Die Daten bleiben auf diesem Gerät, bis du sie selbst exportierst oder löschst.", top = 8)
        }
        button("Verstanden") { app.prefs.noticeAccepted = true; open("sensor") }
    }

    // --- Aufzeichnungen ---

    private fun LinearLayout.list() {
        text("Aufzeichnungen", 20f, bold = true)
        val items = engine.store.list()
        val free = Format.bytes(StatFs(filesDir.path).availableBytes)
        if (items.isEmpty()) {
            text("$free frei", 12f, R.color.muted)
            card {
                text("Noch keine Aufzeichnung.", 15f, bold = true)
                text(
                    if (app.prefs.startMode == StartMode.WITH_RIDE) "Sie beginnt von selbst, sobald du eine Fahrt startest."
                    else "Starte sie im EKG-Feld mit START.", top = 4,
                )
                if (app.demo) text("Noch ist kein Gurt gewählt: Bis dahin werden Beispieldaten aufgezeichnet.", color = R.color.warn, top = 4)
                button("Gurt wählen") { open("sensor") }
            }
            return
        }
        text("${items.size} Stück · ${Format.bytes(items.sumOf { it.sizeBytes })} belegt · $free frei", 12f, R.color.muted)
        text("Antippen für Export oder Löschen", 12f, R.color.muted)
        for (s in items) card {
            isClickable = true
            setOnClickListener { detailId = s.id; open("detail") }
            text("${Format.dateTime(s.startEpochMs)}   ${duration(s)}  ›", 15f, bold = true)
            text("${s.strap ?: "Gurt unbekannt"} · ${Format.bytes(s.sizeBytes)} · ${s.markerCount} Marker", 12f, R.color.muted)
            val (status, color) = status(s)
            text(status, 12f, color, bold = true)
        }
    }

    private fun duration(s: RecordingSummary) = if (s.state == RecordingState.UNREADABLE) "?" else Format.duration(s.durationSec)

    private fun status(s: RecordingSummary): Pair<String, Int> {
        val export = if (s.exported) "exportiert" else "noch nicht exportiert"
        return when {
            s.id == engine.activeId -> "● läuft gerade" to R.color.danger
            s.state == RecordingState.UNREADABLE -> "⚠ Datei nicht lesbar" to R.color.danger
            s.state == RecordingState.DAMAGED -> "⚠ beschädigt · $export" to R.color.warn
            s.state == RecordingState.RECOVERED -> "↻ wiederhergestellt, Ende fehlt · $export" to R.color.warn
            s.gapSeconds > 0 -> "⚠ Lücken ${Format.short(s.gapSeconds)} · $export" to R.color.warn
            else -> "✓ komplett · $export" to R.color.good
        }
    }

    private fun LinearLayout.detail() {
        val id = detailId
        val d = try { id?.let { engine.store.detail(it) } } catch (e: NoSuchElementException) { null }
        if (d == null) return list()
        val s = d.summary
        text(Format.dateTime(s.startEpochMs), 20f, bold = true)
        text("‹ Aufzeichnungen", 12f, R.color.muted).setOnClickListener { open("list") }
        card {
            pair("Dauer", duration(s))
            pair("Sensor", s.strap ?: "unbekannt")
            pair("Marker", s.markerCount.toString())
            pair("Lücken", if (d.gaps.isEmpty()) "keine" else "${d.gaps.size} (${Format.short(s.gapSeconds)})",
                if (d.gaps.isEmpty()) R.color.text else R.color.warn)
            pair("Größe", Format.bytes(s.sizeBytes))
            val (status, color) = status(s)
            text(status, 12f, color, bold = true, top = 8)
        }
        if (s.id == engine.activeId) {
            text("Export und Löschen gehen, sobald die Aufzeichnung beendet ist.", 12f, R.color.muted, top = 8)
            return
        }
        if (s.state != RecordingState.UNREADABLE) button("Per USB exportieren") { export(s) }
        button("Aufzeichnung löschen …", Button.DANGER, top = 20) { confirmDelete(s.id) }
    }

    private fun confirmDelete(id: String) {
        val p = engine.store.deletePrompt(id)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14)); setBackgroundResource(R.drawable.card) }
        box.text("Aufzeichnung löschen?", 18f, bold = true)
        box.text("${Format.dateTime(p.startEpochMs)} · ${Format.duration(p.durationSec)} wird vom Karoo gelöscht.", top = 6)
        box.text(
            if (p.exported) "Schon exportiert. Die Dateien in Documents/EKG bleiben."
            else "Noch nicht exportiert: danach ist sie unwiederbringlich weg.",
            color = if (p.exported) R.color.muted else R.color.danger, bold = !p.exported, top = 4,
        )
        val d = AlertDialog.Builder(this).setView(box).create()
        box.button("Abbrechen", Button.SECONDARY) { d.dismiss() }
        box.button("Aufzeichnung löschen", Button.DANGER) {
            engine.store.delete(id, confirmed = true)
            d.dismiss()
            open("list")
        }
        d.window?.setBackgroundDrawableResource(android.R.color.transparent)
        d.show()
        dialog = d
    }

    // --- USB-Export ---

    private fun export(s: RecordingSummary) {
        val name = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm").withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(s.startEpochMs)) + if (s.strap == "Polar H10") "_H10" else "_Beispiel"
        val out = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "EKG")
        screen = "exporting"
        page("Export läuft …") { text("Bitte warten, die App offen lassen.", 12f, R.color.muted) }
        thread {
            val result = runCatching {
                Thread.sleep(app.exportDelayMs)
                Exporter.export(File(app.recordings, "${s.id}.journal"), out, name)
            }
            result.exceptionOrNull()?.let { Log.w("EKG", "Export gescheitert", it) }
            runOnUiThread { if (screen == "exporting") result.fold(::exported, ::exportFailed) }
        }
    }

    /** Ergebnisseiten hängen am Ergebnis, nicht am Seitennamen. */
    private fun page(title: String, color: Int = R.color.text, content: LinearLayout.() -> Unit) {
        live = null
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(10)) }
        page.text(title, 20f, color, bold = true)
        page.content()
        setContentView(ScrollView(this).apply { setBackgroundColor(getColor(R.color.bg)); addView(page) })
    }

    private fun exported(r: ExportResult) {
        screen = "exported"
        page("✓ Exportiert", R.color.good) {
            val files = listOf(r.edf, r.csv, r.events, r.checksums)
            text("${files.size} Dateien mit Prüfsumme", 12f, R.color.muted)
            card {
                text("Documents › EKG", 12f, R.color.muted)
                for (f in files) {
                    text(f.name, 13f, bold = true, top = 4)
                    text(Format.bytes(f.length()), 11f, R.color.muted)
                }
            }
            card { text("Nächster Schritt: Karoo per USB-C an den Rechner stecken, Ordner „EKG“ kopieren.") }
            button("Fertig") { open("list") }
        }
    }

    private fun exportFailed(e: Throwable) {
        screen = "export_error"
        page("⚠ Export gescheitert", R.color.danger) {
            card {
                text("Es wurde nichts Halbes abgelegt. Die Aufzeichnung ist unverändert auf dem Karoo.")
                text(
                    if (e is ExportException) "Die Dateien ließen sich nicht schreiben. Ist der Speicher voll?"
                    else "Unerwarteter Fehler beim Schreiben.", top = 6,
                )
            }
            button("Noch einmal versuchen") { detailId?.let { id -> export(engine.store.detail(id).summary) } }
            button("Zurück", Button.SECONDARY) { open("detail") }
        }
    }

    // --- Sensor ---

    private val btPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun bluetooth() = getSystemService(BluetoothManager::class.java).adapter

    private fun permitted() = btPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private val scan = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(type: Int, result: ScanResult) {
            val name = result.device.name ?: result.scanRecord?.deviceName ?: return
            if (name.startsWith("Polar H10") && found.put(result.device.address, name) == null && screen == "sensor") show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        found.clear()
        found.putAll(app.testStraps)
        scanUntil = System.currentTimeMillis() + 10_000
        try { bluetooth()?.bluetoothLeScanner?.startScan(scan) } catch (e: SecurityException) { Log.w("EKG", "Suche", e) }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (scanUntil == 0L) return
        scanUntil = 0
        try { bluetooth()?.bluetoothLeScanner?.stopScan(scan) } catch (e: SecurityException) { Log.w("EKG", "Suche", e) }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        if (screen != "sensor") return
        if (permitted()) startScan()
        // nach zweimaligem Ablehnen fragt Android nicht mehr: dann in die App-Einstellungen
        else if (permissions.none { shouldShowRequestPermissionRationale(it) }) startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        show()
    }

    private fun choose(address: String?) {
        app.prefs.strapAddress = address
        engine.applySettings()
        open("contact")
    }

    @SuppressLint("MissingPermission")
    private fun LinearLayout.sensor() {
        text("EKG-Sensor wählen", 20f, bold = true)
        if (engine.activeId != null) {
            text("Während der Aufzeichnung bleibt der Sensor: ${app.strapName}.", top = 6)
            return
        }
        val bt = bluetooth()
        when {
            bt == null || !bt.isEnabled || app.testBluetoothOff -> card(R.drawable.card_warn) {
                text("Bluetooth ist aus", 15f, R.color.warn, bold = true)
                text("Ohne Bluetooth findet der Karoo den Gurt nicht. Schalte es in den Karoo-Einstellungen ein.", top = 4)
                button("Noch einmal prüfen", Button.SECONDARY) { show() }
            }
            !permitted() -> card {
                text("Für die Gurtsuche braucht die App das Bluetooth-Recht.")
                button("Recht geben") { requestPermissions(btPermissions, 1) }
            }
            else -> {
                if (scanUntil == 0L && found.isEmpty()) startScan()
                val status = text("", 12f, R.color.muted)
                fun searching() = System.currentTimeMillis() < scanUntil
                for ((address, name) in found) card(if (address == app.prefs.strapAddress) R.drawable.card_rec else R.drawable.card) {
                    text(name, 15f, bold = true)
                    text("EKG 130 Hz", 12f, R.color.muted)
                    button("Verbinden") { choose(address) }
                }
                val none = card(R.drawable.card_warn) {
                    text("Kein Gurt gefunden", 15f, R.color.warn, bold = true)
                    text("Gurt anlegen und Elektroden anfeuchten, er schaltet erst am Körper ein. Andere gekoppelte Geräte trennen.", top = 4)
                    button("Noch einmal suchen", Button.SECONDARY) { startScan(); show() }
                }
                live = {
                    status.text = if (searching()) "Suche läuft … ${found.size} gefunden" else "${found.size} gefunden"
                    none.visibility = if (!searching() && found.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                }
                live?.invoke()
            }
        }
        card(if (app.demo) R.drawable.card_rec else R.drawable.card) {
            text("Beispieldaten", 15f, bold = true)
            text("Nachgespieltes Signal zum Ausprobieren ohne Gurt. Kein echtes EKG.", 12f, R.color.muted)
            button("Mit Beispieldaten prüfen", Button.SECONDARY) { choose(null) }
        }
    }

    private fun LinearLayout.contact() {
        text("Kontakt prüfen", 20f, bold = true)
        text("${app.strapName} · noch keine Aufzeichnung", 12f, R.color.muted)
        val trace = TraceView(context) { engine.recentSamples(6) }
        card { addView(trace, LinearLayout.LayoutParams(-1, dp(56))) }
        lateinit var state: TextView
        lateinit var beats: TextView
        lateinit var hint: TextView
        card {
            state = text("", 20f, bold = true)
            beats = text("", 13f, top = 4)
            hint = text("", 12f, R.color.muted)
        }
        button("Fertig") { open("list") }
        button("Noch einmal prüfen", Button.SECONDARY) { engine.applySettings(); open("contact") }
        live = {
            val c = engine.contactState()
            val (label, color) = when (c) {
                ContactState.CHECKING -> "Wird geprüft …" to R.color.text
                ContactState.GOOD -> "▂▄▆█ Gut" to R.color.good
                ContactState.POOR -> "▂ Schlecht" to R.color.warn
                ContactState.NONE -> "Kein Signal" to R.color.danger
            }
            state.text = label
            state.setTextColor(getColor(color))
            val values = engine.recentSamples(10)
            beats.text = if (c == ContactState.GOOD && values.size >= 1300) "Herzschläge erkannt: ${countBeats(values, 130)} in 10 s" else ""
            hint.text = when (c) {
                ContactState.POOR -> "Gurt anfeuchten, fester anlegen, direkt auf die Haut."
                ContactState.NONE -> "Sitzt der Gurt am Körper? Ist er in der Nähe?"
                ContactState.CHECKING -> "Dauert etwa 10 Sekunden. Ruhig sitzen."
                ContactState.GOOD -> "Der Gurt sitzt gut."
            }
            trace.invalidate()
        }
        live?.invoke()
    }

    // --- Einstellungen ---

    private fun LinearLayout.settings() {
        text("Start der Aufzeichnung", 20f, bold = true)
        for ((mode, title, sub) in listOf(
            Triple(StartMode.WITH_RIDE, "Mit der Fahrt", "Empfohlen. Nichts zu vergessen."),
            Triple(StartMode.MANUAL, "Von Hand", "Start und Stopp im EKG-Feld."),
        )) {
            val on = app.prefs.startMode == mode
            card(if (on) R.drawable.card_rec else R.drawable.card) {
                isClickable = true
                setOnClickListener { app.prefs.startMode = mode; engine.applySettings(); show() }
                text((if (on) "◉ " else "○ ") + title, 15f, bold = true)
                text(sub, 12f, R.color.muted)
            }
        }
        card {
            addView(Switch(context).apply {
                text = "Bei Pause von Hand anhalten"
                textSize = 14f
                setTextColor(getColor(R.color.text))
                isChecked = app.prefs.stopOnManualPause
                setOnCheckedChangeListener { _, v -> app.prefs.stopOnManualPause = v; engine.applySettings() }
            })
            text("Auto-Pause (Ampel) hält nie an.", 12f, R.color.muted)
        }
        card {
            text("Controller-Taste", 15f, bold = true)
            text("In den Karoo-Einstellungen eine Taste mit „EKG-Marker setzen“ belegen. Die Rundentaste markiert immer.", 12f, R.color.muted)
        }
        if (engine.activeId != null) text("Änderungen gelten ab der nächsten Aufzeichnung.", 12f, R.color.warn, top = 6)
        text(NOT_MEDICAL, 11f, R.color.muted, top = 10, center = true)
    }

    // --- Vorschau (10 s) ---

    private fun LinearLayout.preview() {
        text("EKG-Vorschau", 20f, bold = true)
        val sub = text("", 12f, R.color.muted)
        val trace = TraceView(context) { engine.recentSamples(6) }
        lateinit var off: TextView
        card {
            off = text("", 11f, R.color.muted)
            addView(trace, LinearLayout.LayoutParams(-1, dp(90)))
        }
        lateinit var state: TextView
        lateinit var gaps: TextView
        card {
            state = text("", 16f, bold = true)
            gaps = text("", 12f, R.color.muted, top = 4)
        }
        if (engine.activeId != null) button("⚑ Marker setzen") { engine.marker(MarkerSource.FIELD_TAP) }
        button("Zurück zur Fahrtseite", Button.SECONDARY) { finish() }
        live = {
            val left = (previewUntil - System.currentTimeMillis() + 999) / 1000
            if (left <= 0) finish()
            val f = engine.field()
            sub.text = "${app.strapName} · 130 Hz · ${f.title}"
            off.text = "letzte 6 s · schaltet sich in $left s aus"
            state.text = f.headline
            state.setTextColor(getColor(if (f.contact == ContactState.POOR) R.color.warn else R.color.text))
            gaps.text = "${f.savedText ?: ""} · Lücken: ${f.gapText} · ${f.markerText}"
            trace.invalidate()
        }
        live?.invoke()
    }
}
