package de.ekgkaroo

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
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
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import ekg.core.ContactState
import ekg.core.ExportException
import ekg.core.ExportResult
import ekg.core.Exporter
import ekg.core.Format
import ekg.core.MarkerSource
import ekg.core.MitBihSource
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

private const val SCAN_MS = 10_000L

class MainActivity : Activity() {
    private val app get() = application as App
    private val engine get() = app.engine
    private val handler = Handler(Looper.getMainLooper())
    private var screen = "list"
    private var detailId: String? = null
    private var dialog: Dialog? = null
    private var live: (() -> Unit)? = null
    private var scroller: ScrollView? = null
    private var shown = ""
    private var previewUntil = 0L
    private val found = LinkedHashMap<String, String>() // address to name
    private var scanUntil = 0L
    private var scanFailed = false
    /** Pages with a live signal keep the strap connected. */
    private val looking: () -> Unit = { runOnUiThread { live?.invoke() } }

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
        app.updates.onChange = { runOnUiThread { if (screen == "list" || screen == "settings") show() } }
        app.updates.check()
        show()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        app.removeViewer(looking)
        app.updates.onChange = null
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
        if (screen == "contact" || screen == "preview") app.addViewer(looking) else app.removeViewer(looking)
        // beim Neuzeichnen derselben Seite an der Stelle bleiben
        val y = if (shown == screen) scroller?.scrollY ?: 0 else 0
        shown = screen
        live = null
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(10)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)) }
        page.isFocusableInTouchMode = true // sonst springt die Tastatur auf das Adressfeld
        val scroll = ScrollView(this).apply { addView(page) }
        scroller = scroll
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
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
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun tabs() = LinearLayout(this).apply {
        setBackgroundColor(getColor(R.color.card))
        val active = when (screen) { "sensor", "contact" -> "sensor"; "settings" -> "settings"; else -> "list" }
        for ((key, label) in listOf("sensor" to "Gurt", "list" to "Aufzeichnungen", "settings" to "Einstellungen")) {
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
        app.updates.available?.let { r ->
            card(R.drawable.card_warn) {
                isClickable = true
                setOnClickListener { open("settings") }
                text("Neue Version ${r.version} verfügbar ›", 14f, R.color.warn, bold = true)
            }
        }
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
            pair("Gurt", s.strap ?: "unbekannt")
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
        val name = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss").withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(s.startEpochMs)) + if (s.strap == "Polar H10") "_H10" else "_Beispiel"
        val out = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "EKG")
        screen = "exporting"
        page("Export läuft …") {
            addView(ProgressBar(context), LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(12) })
            text("Bitte warten, die App offen lassen.", 12f, R.color.muted, top = 8)
        }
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
                    // Umbruch nur vor der Endung, nicht mitten in „ereignisse“
                    text(f.name.replaceFirst(".", "\u200B."), 13f, bold = true, top = 4)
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
            if (offer(result.device.address, result.scanRecord?.deviceName ?: result.device.name) && screen == "sensor") show()
        }
        override fun onScanFailed(errorCode: Int) {
            Log.w("EKG", "Scan failed with $errorCode")
            scanFailed = true
            stopScan()
            if (screen == "sensor") show()
        }
    }

    private fun offer(address: String, name: String?) = name?.startsWith("Polar H10") == true && found.put(address, name) == null

    @SuppressLint("MissingPermission")
    private fun startScan() {
        found.clear()
        found.putAll(app.testStraps)
        scanFailed = false
        scanUntil = System.currentTimeMillis() + SCAN_MS
        try {
            // a strap that is already connected (e.g. as heart rate sensor of the Karoo) may not advertise any more
            val manager = getSystemService(BluetoothManager::class.java)
            for (d in manager.getConnectedDevices(BluetoothProfile.GATT)) offer(d.address, d.name)
            manager.adapter.bluetoothLeScanner?.startScan(null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
            handler.postDelayed(endOfScan, SCAN_MS)
        } catch (e: SecurityException) { Log.w("EKG", "Scan", e) }
    }

    private val endOfScan = Runnable { stopScan() }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (scanUntil == 0L) return
        scanUntil = 0
        handler.removeCallbacks(endOfScan)
        try { bluetooth()?.bluetoothLeScanner?.stopScan(scan) } catch (e: SecurityException) { Log.w("EKG", "Scan", e) }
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
        text("EKG-Gurt wählen", 20f, bold = true)
        if (engine.activeId != null) {
            text("Während der Aufzeichnung bleibt der Gurt: ${app.strapName}.", top = 6)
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
                if (scanUntil == 0L && found.isEmpty() && !scanFailed) startScan()
                val status = text("", 12f, R.color.muted)
                fun searching() = System.currentTimeMillis() < scanUntil
                for ((address, name) in found) card(if (address == app.prefs.strapAddress) R.drawable.card_rec else R.drawable.card) {
                    text(name, 15f, bold = true)
                    text("EKG 130 Hz", 12f, R.color.muted)
                    button("Verbinden") { choose(address) }
                }
                val none = card(R.drawable.card_warn) {
                    text("Kein Gurt gefunden", 15f, R.color.warn, bold = true)
                    text(if (scanFailed) "Die Suche ließ sich nicht starten. Bluetooth aus- und wieder einschalten, dann noch einmal suchen."
                        else "Gurt anlegen und Elektroden anfeuchten, er schaltet erst am Körper ein. Andere gekoppelte Geräte trennen.", top = 4)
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
            text("Nachgespieltes Signal zum Ausprobieren ohne Gurt. Kein EKG von dir.", 12f, R.color.muted)
            button("Mit Beispieldaten prüfen", Button.SECONDARY) { choose(null) }
            button("Mit Forschungs-EKG prüfen", Button.SECONDARY) { choose(MITBIH) }
            text(MitBihSource.ATTRIBUTION, 10f, R.color.muted, top = 4)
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
        text(NOT_MEDICAL, 11f, R.color.muted)
        if (app.updates.available != null) version()
        text("Start der Aufzeichnung", 20f, bold = true, top = 8)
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
        if (app.updates.available == null) version()
    }

    // --- Version und Updates ---

    private fun LinearLayout.version() {
        val release = app.updates.available
        card(if (release != null) R.drawable.card_warn else R.drawable.card) {
            if (release != null) {
                text("Neue Version ${release.version} verfügbar", 15f, R.color.warn, bold = true)
                release.notes?.let { text(it, 12f, top = 2) }
                // Der Karoo selbst kennt nur die beim Bauen eingebaute Adresse, nicht eine hier eingetippte
                val how = if (app.prefs.manifestUrl == BuildConfig.MANIFEST_URL) "in der App-Verwaltung des Karoo aktualisieren"
                    else "wie beim ersten Mal vom Rechner aus"
                text("Installieren: $how. Die App nicht löschen: dabei gingen die Aufzeichnungen verloren.", 12f, R.color.muted, top = 4)
            } else {
                text("Version und Updates", 15f, bold = true)
            }
            text("Installiert: ${BuildConfig.VERSION_NAME}", 12f, R.color.muted, top = 4)
            val url = EditText(context).apply {
                setText(app.prefs.manifestUrl)
                hint = "Adresse der manifest.json"
                textSize = 12f
                setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                imeOptions = EditorInfo.IME_ACTION_DONE
                setTextColor(getColor(R.color.text))
                setHintTextColor(getColor(R.color.muted))
            }
            addView(url, gap(2))
            app.updates.status()?.let { text(it, 12f, if (app.updates.error != null) R.color.warn else R.color.muted) }
            button("Nach neuer Version suchen", Button.SECONDARY) {
                app.prefs.manifestUrl = url.text.toString().trim()
                app.updates.check(force = true)
                show()
            }
        }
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
