package de.ekgkaroo

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.util.Log
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import ekg.core.ContactState
import ekg.core.ExportException
import ekg.core.ExportResult
import ekg.core.Exporter
import ekg.core.FieldAction
import ekg.core.FieldKind
import ekg.core.Format
import ekg.core.JournalContents
import ekg.core.MarkerSource
import ekg.core.MitBihSource
import ekg.core.RecordingDetail
import ekg.core.RecordingState
import ekg.core.RecordingSummary
import ekg.core.StartMode
import ekg.core.countBeats
import ekg.transfer.TransferEvent
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

private const val NOT_MEDICAL = "Kein Medizinprodukt. Keine Diagnose, kein Ersatz für ärztliche Untersuchung. Bei Beschwerden zum Arzt."
/** The page with the curve closes by itself: the ride page is what matters. */
private const val CURVE_PAGE_MS = 10_000L
/** Height of a line that has room for the stamp, whether it is there or not. */
private const val STAMP_LINE = 25

/** These pages say something about the recordings, so they read the list. */
private val WITH_LIST = setOf("list", "settings", "send", "pair")

/** All pages of the app, built in code: the strap, the recordings, the settings, and the curve during a ride. */
class MainActivity : Activity() {
    private val app get() = application as App
    private val engine get() = app.engine
    private val handler = Handler(Looper.getMainLooper())
    private var screen = "list"
    private var detailId: String? = null
    private var dialog: Dialog? = null
    /** Something new came while a question was open: the page follows when it is answered. */
    private var late = false
    private var live: (() -> Unit)? = null
    private var scroller: ScrollView? = null
    private var shown = ""
    private var curveUntil = 0L
    private var recordings: List<RecordingSummary>? = null
    /** The page with the QR code ("send" for the recording [detailId], "pair"). */
    private var handover: Handover? = null
    private lateinit var search: StrapSearch
    /** Pages with a live signal keep the strap connected. */
    private val looking: () -> Unit = { runOnUiThread { live?.invoke() } }
    private val transferred: (TransferEvent, Boolean) -> Unit = { e, byCode -> runOnUiThread { if (!isDestroyed) on(e, byCode) } }

    private val ticker = object : Runnable {
        override fun run() {
            handover?.tick()
            bluetoothTick()
            if (screen == "curve" || handover != null) live?.invoke()
            handler.postDelayed(this, 500)
        }
    }

    private var shownBluetooth = BluetoothState.READY
    /** The strap page asks for the permission by itself, but only once. */
    private var permissionAsked = false
    private var permissionTapped = false

    /** The strap page goes on by itself as soon as Bluetooth is there. */
    private fun bluetoothTick() {
        if (!app.radioOn) app.bluetooth.stillOff()
        if (screen != "strap" || !app.prefs.noticeAccepted || app.bluetoothState == shownBluetooth) return
        search.leave()
        follow()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        search = StrapSearch(this, app) { if (screen == "strap") show() }
        screen = state?.getString("screen") ?: intent.getStringExtra("screen") ?: "list"
        detailId = state?.getString("detail")
        handover = handover(screen)
        if (screen == "curve") stayOnCurve()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("screen")?.let { open(it) }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        // a page that is done would only start all over again
        out.putString("screen", if (handover?.step == Handover.Step.DONE) if (screen == "pair") "settings" else "detail" else screen)
        out.putString("detail", detailId)
    }

    override fun onStart() {
        super.onStart()
        app.transfer.onEvent = transferred
        app.transfer.appOpen(this, true)
        handover?.returned()
    }

    override fun onStop() {
        if (app.transfer.onEvent === transferred) app.transfer.onEvent = null // or the page that has come instead
        app.transfer.appOpen(this, false)
        app.searchPage(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        app.updates.onChange = { runOnUiThread { if (screen == "list" || screen == "settings") follow() } }
        app.updates.check()
        if (screen in WITH_LIST) load()
        show()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        app.removeViewer(looking)
        app.updates.onChange = null
        search.stop()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            "detail", "exported" -> open("list")
            "export_error" -> open("detail")
            "contact" -> open("strap")
            "licenses", "pair" -> open("settings")
            "send" -> open("detail")
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun open(next: String) {
        search.leave()
        handover?.leave()
        screen = next
        handover = handover(next)
        if (next == "curve") stayOnCurve()
        if (next in WITH_LIST) load()
        show()
        handover?.ask()
    }

    private fun handover(screen: String): Handover? {
        val changed = { new: Boolean -> if (new) show() else live?.invoke(); if (new && handover?.step == Handover.Step.DONE) load() }
        return when (screen) {
            "send" -> detailId?.let { Handover(app, it, changed) }
            "pair" -> Handover(app, null, changed)
            else -> null
        }
    }

    /** Something happened between the Karoo and the iPhone. */
    private fun on(e: TransferEvent, byCode: Boolean) {
        val h = handover
        if (e is TransferEvent.Unpaired && screen == "pair") return open("settings")
        if (e is TransferEvent.Received || e is TransferEvent.Unpaired) load()
        if (h != null) h.on(e, byCode) else live?.invoke()
    }

    /** The page with what is new, but an open question stays where it is. */
    private fun follow() { if (dialog != null) late = true else if (!isFinishing) show() }

    private fun stayOnCurve() { curveUntil = System.currentTimeMillis() + CURVE_PAGE_MS }

    /** Builds the page anew: the content scrolls, the three tabs stay below. */
    private fun show() {
        dialog.also { dialog = null }?.dismiss()
        late = false
        // the same page again: stay where the reader is
        val y = if (shown == screen) scroller?.scrollY ?: 0 else 0
        shown = screen
        live = null
        val strapPage = app.prefs.noticeAccepted && screen == "strap"
        app.searchPage(strapPage)
        // first the permission, then the Karoo is asked for Bluetooth
        if (strapPage && engine.activeId == null && !search.permitted && !permissionAsked) {
            permissionAsked = true
            requestPermissions(search.permissions, 1)
        }
        if (screen == "contact" || screen == "curve") app.addViewer(looking) else app.removeViewer(looking)
        if (app.prefs.noticeAccepted && screen == "curve") { setContentView(curve()); live?.invoke(); return }
        val page = column(this).apply { setPadding(dp(10), dp(10), dp(10), dp(14)) }
        if (!app.prefs.noticeAccepted) page.notice() else when (screen) {
            "detail" -> page.detail()
            "strap" -> page.strap()
            "contact" -> page.contact()
            "settings" -> page.settings()
            "licenses" -> page.licenses()
            "send", "pair" -> handover?.let { page.handover(it) } ?: page.list()
            else -> page.list() // also "exported" after a restart, when the result is gone
        }
        frame(page, tabs = app.prefs.noticeAccepted && handover == null)
        scroller?.post { scroller?.scrollTo(0, y) }
        live?.invoke()
    }

    private fun frame(page: View, tabs: Boolean) {
        val root = column(this).apply { setBackgroundColor(getColor(R.color.desk)); clipChildren = true } // the tabs stay in front
        val scroll = ScrollView(this).apply { addView(page); isVerticalScrollBarEnabled = false }
        scroller = scroll
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (tabs) {
            root.addView(View(this).apply { setBackgroundColor(getColor(R.color.line)) }, LinearLayout.LayoutParams(-1, 1))
            root.addView(tabs())
        }
        setContentView(root)
    }

    private fun LinearLayout.handover(h: Handover) {
        keepScreenOn = h.needsScreen
        live = handoverPage(h, { id -> recordings?.firstOrNull { it.id == id } }, pending()?.size ?: 0,
            back = { open(if (h.id == null) "settings" else "detail") }, done = { open(if (h.id == null) "settings" else "list") })
    }

    /** What the paired iPhone does not have yet; null = not read yet. */
    private fun pending() = recordings?.filter { it.canLeave && it.id != engine.activeId && !app.transfer.onPhone(it.phone) }

    private fun tabs() = LinearLayout(this).apply {
        setPadding(dp(5), dp(4), dp(5), dp(4))
        val active = when (screen) { "strap", "contact" -> "strap"; "settings", "licenses" -> "settings"; else -> "list" }
        for ((key, name, icon) in listOf(
            Triple("strap", "Gurt", R.drawable.ic_tab_strap),
            Triple("list", "Aufzeichnungen", R.drawable.ic_tab_list),
            Triple("settings", "Einstellungen", R.drawable.ic_tab_settings),
        )) {
            val on = key == active
            addView(column(context).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(44)
                if (on) setBackgroundResource(R.drawable.tab_on)
                addView(ImageView(context).apply { setImageResource(icon); setColorFilter(getColor(if (on) R.color.rec else R.color.ink)) },
                    LinearLayout.LayoutParams(dp(20), dp(18)))
                addView(label(context, name, 10f, bold = on), LinearLayout.LayoutParams(-2, -2))
                isClickable = true
                isSelected = on
                setOnClickListener { open(key) }
            }, LinearLayout.LayoutParams(0, -2, if (key == "list") 1.2f else 1f))
        }
    }

    // --- First start ---

    private fun LinearLayout.notice() {
        heading("Kein Medizinprodukt")
        sheet {
            text("Diese App zeichnet das EKG deines Brustgurts auf. Sie stellt keine Diagnose und ersetzt keine ärztliche Untersuchung.")
            text("Bei Beschwerden (Brustschmerz, Atemnot, Schwindel, Herzstolpern) Fahrt abbrechen und zum Arzt, im Notfall 112.", bold = true, top = 8)
            text("Die Daten bleiben auf diesem Gerät, bis du sie selbst exportierst, ans iPhone überträgst oder löschst.", top = 8)
        }
        key("Verstanden", top = 12) { app.prefs.noticeAccepted = true; open("strap") }
    }

    // --- Recordings ---

    /** Reading long rides takes a moment, so it never happens on the page itself. */
    private fun load() {
        thread {
            Thread.sleep(app.delayMs)
            val all = engine.store.list()
            runOnUiThread { recordings = all; if (screen in WITH_LIST) follow() }
        }
    }

    private fun LinearLayout.list() {
        heading("Aufzeichnungen")
        val all = recordings
        val free = Format.bytes(StatFs(filesDir.path).availableBytes)
        when {
            all == null -> text("Aufzeichnungen werden gelesen …", 12f, R.color.muted)
            all.isEmpty() -> text("$free frei", 12f, R.color.muted)
            else -> text("${howMany(all.size)} · " +
                "${Format.bytes(all.sumOf { it.sizeBytes })} belegt · " + "$free frei".replace(' ', '\u00a0'), 12f, R.color.muted)
        }
        app.updates.available?.let { r ->
            sheet(R.drawable.paper_warn) {
                isClickable = true
                setOnClickListener { open("settings") }
                text("Neue Version ${r.version} verfügbar ›", 14f, R.color.warn, bold = true)
            }
        }
        if (all != null && all.isEmpty()) sheet {
            text("Noch keine Aufzeichnung.", 15f, bold = true)
            text(when {
                app.prefs.startMode != StartMode.WITH_RIDE -> "Starte sie im EKG-Feld mit „Starten“."
                app.demo -> "Mit der Fahrt beginnt sie erst, wenn ein Gurt gewählt ist."
                else -> "Sie beginnt von selbst, sobald du eine Fahrt startest."
            }, top = 4)
            if (app.demo) text("Noch ist kein Gurt gewählt.", color = R.color.warn, top = 4)
            key("Gurt wählen") { open("strap") }
        }
        if (all == null) repeat(minOf(3, engine.store.count)) { blank() }
        val lines = all.orEmpty().associateWith { torn(it) }
        live = { for ((s, line) in lines) line?.phone(s.id, s.phone); keepScreenOn = app.transfer.sending != null }
        text(NOT_MEDICAL, 11f, R.color.muted, top = 12)
    }

    /** Returns the line about the iPhone, null = this recording cannot leave the Karoo. */
    private fun LinearLayout.torn(s: RecordingSummary): TextView? {
        var phone: TextView? = null
        val card = TornStrip(context)
        card.setOnClickListener { detailId = s.id; open("detail") }
        card.row {
            setPadding(dp(8), dp(6), dp(12), dp(3))
            addView(label(context, Format.day(s.startEpochMs, System.currentTimeMillis()), 14f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(label(context, duration(s), 13f))
        }
        s.preview?.let { p -> card.addView(StripView(context, small = true).apply { show(p) }, LinearLayout.LayoutParams(-1, dp(40))) }
        card.column {
            setPadding(dp(8), dp(3), dp(12), dp(7))
            row {
                minimumHeight = dp(STAMP_LINE)
                addView(label(context, if (s.markerCount == 1) "1 Marker" else "${s.markerCount} Marker", 12f, R.color.muted), LinearLayout.LayoutParams(0, -2, 1f))
                if (sample(s)) addView(stamp(context)) else addView(label(context, s.strap ?: "Gurt unbekannt", 12f, R.color.muted))
            }
            val (status, color) = status(s)
            text(status, 12f, color, top = 2)
            if (s.canLeave && s.id != engine.activeId) phone = text("", 12f, top = 2)
        }
        addView(card, gap(context, 9))
        return phone
    }

    /** Whether the iPhone has it, or how far it is; [short] next to the word "iPhone". */
    private fun TextView.phone(id: String, phone: String?, short: Boolean = false) {
        val now = app.transfer.sending?.takeIf { it.id == id }
        val there = phone != null
        val to = if (short) "" else "ans iPhone "
        text = when {
            now != null -> "↑ wird gerade übertragen · ${now.sent * 100 / now.size} %"
            app.transfer.onPhone(phone) -> "✓ ${to}übertragen"
            there -> "✓ schon einmal ${to}übertragen" // by QR code, or before another pairing
            else -> "noch nicht ${to}übertragen"
        }
        typeface = font(now != null)
        setTextColor(getColor(if (now != null) R.color.pen else if (there) R.color.ok else if (short) R.color.ink else R.color.muted))
    }

    /** The place of a recording whose file is still being read: the same strip, nothing written on it yet. */
    private fun LinearLayout.blank() {
        fun LinearLayout.bar(width: Int, size: Float, top: Int = 0) = addView(label(context, "", size).apply {
            background = InsetDrawable(ColorDrawable(getColor(R.color.line)), 0, dp(3), 0, dp(3))
            setPadding(0, 0, 0, 0) // the background brings its insets along; the line must stay as high as one with text
        }, LinearLayout.LayoutParams(dp(width), -2).apply { topMargin = dp(top) })
        val card = TornStrip(context)
        card.isClickable = false
        card.column { setPadding(dp(8), dp(6), dp(12), dp(3)); bar(104, 14f) }
        card.addView(StripView(context, small = true), LinearLayout.LayoutParams(-1, dp(40)))
        card.column { setPadding(dp(8), dp(3), dp(12), dp(7)); row { minimumHeight = dp(STAMP_LINE); bar(56, 12f) }; bar(150, 12f, top = 2); bar(170, 12f, top = 2) }
        addView(card, gap(context, 9))
    }

    private fun LinearLayout.column(content: LinearLayout.() -> Unit) = addView(column(context).apply(content))

    private fun sample(s: RecordingSummary) = s.strap?.startsWith("Beispiel") == true

    private fun duration(s: RecordingSummary) = if (s.state == RecordingState.UNREADABLE) "?" else Format.duration(s.durationSec)

    private fun status(s: RecordingSummary): Pair<String, Int> {
        val export = if (s.exported) "exportiert" else "noch nicht exportiert"
        return when {
            s.id == engine.activeId -> "● läuft gerade" to R.color.rec
            s.state == RecordingState.UNREADABLE -> "▲ Datei nicht lesbar" to R.color.rec
            s.state == RecordingState.DAMAGED -> "▲ beschädigt · $export" to R.color.warn
            s.state == RecordingState.RECOVERED -> "▲ gerettet, das Ende fehlt · $export" to R.color.warn
            s.gapSeconds > 0 -> "▲ Lücken ${Format.short(s.gapSeconds)} · $export" to R.color.warn
            else -> "✓ komplett · $export" to R.color.muted
        }
    }

    // --- One recording ---

    private fun LinearLayout.detail() {
        val id = detailId ?: return list()
        val s = recordings?.firstOrNull { it.id == id }
        val back = label(context, "‹ Aufzeichnungen", 13f, bold = true).apply {
            minHeight = dp(36); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { open("list") }
        }
        addView(back)
        val title = heading(if (s != null) Format.day(s.startEpochMs, System.currentTimeMillis()) else "")
        val rest = column(context)
        val sheet = StripView(context)
        // the sheet is there at once, the line follows as soon as the file is read
        addView(sheet, LinearLayout.LayoutParams(-1, dp(110)).apply { topMargin = dp(6); marginStart = -dp(10); marginEnd = -dp(10) })
        addView(rest)
        thread {
            val d = try { engine.store.detail(id) } catch (e: NoSuchElementException) { null }
            runOnUiThread {
                if (screen != "detail" || detailId != id || isFinishing) return@runOnUiThread
                if (d == null) return@runOnUiThread open("list")
                title.text = Format.day(d.summary.startEpochMs, System.currentTimeMillis())
                rest.reading(d, sheet)
            }
        }
    }

    private fun LinearLayout.reading(d: RecordingDetail, sheet: StripView) {
        val s = d.summary
        val c = d.contents
        val readable = c != null && c.sampleCount > 0
        if (readable) strip(c!!, sheet, sample(s)) else sheet.visibility = View.GONE
        val finished = s.id != engine.activeId
        if (!finished) text("Export und Löschen gehen, sobald die Aufzeichnung beendet ist.", 12f, R.color.muted, top = 8)
        else if (readable) {
            key("Exportieren (EDF+ und CSV)") { export(s) }
            if (s.canLeave) key("Ans iPhone übertragen", Key.SECOND) { open("send") }
        }
        else if (c != null) text("Vom Gurt kam kein Signal an, es gibt nichts zu exportieren.", 13f, top = 8)

        val (status, color) = status(s)
        text(status, 13f, color, bold = true, top = 10)
        sheet {
            if (finished && s.canLeave) {
                val phone = pair("iPhone", "")
                live = { phone.phone(s.id, runCatching { engine.store.phone(s.id) }.getOrNull(), short = true) }
                live?.invoke()
            }
            pair("Dauer", duration(s))
            pair("Lücken", if (d.gaps.isEmpty()) "keine" else "${d.gaps.size} (${Format.short(s.gapSeconds)})", if (d.gaps.isEmpty()) R.color.ink else R.color.warn)
            pair("Gurt", s.strap ?: "unbekannt")
            pair("Marker", if (d.markers.isEmpty()) "keine" else "${d.markers.size}")
            pair("Größe", Format.bytes(s.sizeBytes), last = true)
        }
        if (finished) key("Aufzeichnung löschen …", Key.SECOND, top = 14) { confirmDelete(s.id) }
        text(NOT_MEDICAL, 11f, R.color.muted, top = 12)
    }

    /** Six seconds at a time, pulled with the finger or turned with the keys; below the whole recording. */
    private fun LinearLayout.strip(c: JournalContents, sheet: StripView, sample: Boolean) {
        val count = resources.displayMetrics.widthPixels * RATE / Scale.PAGE.pxPerSec
        var from = 0
        lateinit var where: TextView
        lateinit var overview: Overview
        lateinit var scale: TextView
        fun go(to: Int) {
            from = to.coerceIn(0, maxOf(0, c.sampleCount - count))
            sheet.show(c.strip(from, minOf(count, c.sampleCount)), from)
            overview.show(from, count)
            fun time(at: Int) = Format.short(c.seconds(minOf(at, c.sampleCount).toLong()))
            where.text = "${time(from)} – ${time(from + count)} von ${time(c.sampleCount)}"
            scale.text = "${sheet.scaleLabel()} · ungefiltert"
        }
        row(4) {
            where = label(context, "", 12f, R.color.muted)
            addView(where, LinearLayout.LayoutParams(0, -2, 1f))
            if (sample) addView(stamp(context))
        }
        scale = text("", 12f, R.color.muted, top = 1)
        overview = Overview(context, c) { go(it) }
        addView(overview, LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(8) })
        keys(key(context, "‹ Zurück", Key.SECOND) { go(from - count) }, key(context, "Weiter ›", Key.SECOND) { go(from + count) })
        sheet.onPull { go(from + it) }
        sheet.post { go((c.markers.firstOrNull()?.let(c::place) ?: 0) - count / 2) }

        val shown = 4
        fun LinearLayout.marks(all: Boolean) {
            removeAllViews()
            val list = if (all) c.markers else c.markers.take(shown)
            list.forEachIndexed { i, m ->
                pair("Marker ${i + 1}", "${Format.short(c.seconds(m))} ›", labelColor = R.color.pen) {
                    go(c.place(m) - count / 2)
                    scroller?.scrollTo(0, 0)
                }
            }
            if (!all && c.markers.size > shown) pair("Alle ${c.markers.size} Marker zeigen", "›", last = true) { marks(true) }
        }
        if (c.markers.isNotEmpty()) column { setPadding(0, dp(6), 0, 0); marks(false) }
    }

    private fun confirmDelete(id: String) {
        val p = engine.store.deletePrompt(id)
        val there = p.phone != null
        ask("Aufzeichnung löschen?", "Aufzeichnung löschen", {
            text("${Format.day(p.startEpochMs, System.currentTimeMillis())} · ${Format.duration(p.durationSec)} wird vom Karoo gelöscht.", top = 6)
            if (there) text(SpannableStringBuilder().apply {
                append(if (app.transfer.onPhone(p.phone)) "✓ Sie ist auf dem iPhone angekommen." else "✓ Sie ist schon einmal auf einem iPhone angekommen.", ForegroundColorSpan(getColor(R.color.ok)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(TypefaceSpan(font(true)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (!p.exported) append(" Hast du sie dort schon gelöscht, ist sie danach ganz weg.")
            }, top = 4)
            if (p.exported) text("Schon exportiert. Die Dateien in Documents/EKG bleiben.", color = R.color.muted, top = 4)
            else if (!there) text("Noch nicht exportiert und nicht ans iPhone übertragen: danach ist sie unwiederbringlich weg.", color = R.color.rec, bold = true, top = 4)
        }) {
            engine.store.delete(id, confirmed = true)
            recordings = recordings?.filter { it.id != id }
            open("list")
        }
    }

    /** A question before something that cannot be taken back. */
    private fun ask(title: String, yes: String, content: LinearLayout.() -> Unit, act: () -> Unit) {
        val box = column(this).apply { setPadding(dp(14), dp(14), dp(14), dp(14)); setBackgroundResource(R.drawable.paper) }
        box.text(title, 18f, bold = true)
        box.content()
        val d = AlertDialog.Builder(this).setView(box).create()
        box.key("Abbrechen", Key.SECOND, top = 12) { d.dismiss() }
        box.key(yes, Key.ALERT) { d.dismiss(); act() }
        d.window?.setBackgroundDrawableResource(android.R.color.transparent)
        d.setOnDismissListener { if (dialog === d) { dialog = null; if (late) follow() } }
        d.show()
        dialog = d
    }

    // --- Export ---

    private fun export(s: RecordingSummary) {
        val name = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss").withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(s.startEpochMs)) + if (s.strap == "Polar H10") "_H10" else "_Beispiel"
        val out = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "EKG")
        screen = "exporting"
        lateinit var done: TextView
        lateinit var bar: ProgressBar
        page {
            heading("Export läuft …")
            sheet {
                done = text("0 % fertig", 19f, bold = true)
                bar = bar(context, R.color.pen)
                addView(bar, LinearLayout.LayoutParams(-1, dp(16)))
                text("EDF+, CSV und Prüfsumme werden geschrieben. Bitte die App offen lassen.", top = 4)
            }
        }
        thread {
            val result = runCatching {
                Exporter.export(File(app.recordings, "${s.id}.journal"), out, name) { percent ->
                    Thread.sleep(app.delayMs / 100)
                    runOnUiThread { done.text = "$percent % fertig"; bar.progress = percent }
                }
            }
            result.exceptionOrNull()?.let { Log.w("EKG", "Export failed", it) }
            runOnUiThread { if (screen == "exporting") result.fold(::exported, ::exportFailed) }
        }
    }

    /** Pages that belong to a result, not to a name. */
    private fun page(content: LinearLayout.() -> Unit) {
        live = null
        frame(column(this).apply { setPadding(dp(10), dp(10), dp(10), dp(14)); content() }, tabs = false)
    }

    private fun exported(r: ExportResult) {
        screen = "exported"
        page {
            heading("Exportiert")
            text("✓ 4 Dateien mit Prüfsumme", 13f, R.color.ok, bold = true, top = 2)
            sheet {
                text("Documents › EKG", 12f, R.color.muted)
                text(r.edf.name.substringBefore('.'), 13f, bold = true, top = 2)
                // one name, four endings
                for (f in listOf(r.edf, r.csv, r.events, r.checksums)) text(".${f.name.substringAfter('.')} · ${Format.bytes(f.length())}", 12f, top = 2)
            }
            sheet {
                text("Nächster Schritt: Karoo per USB-C an den Rechner stecken, Ordner „EKG“ kopieren.")
                text("Ein Mac zeigt den Karoo nicht von selbst an. Wie es dort geht, steht auf github.com/MagicalWig34653/ekg-karoo unter „Dateien holen“.", 12f, R.color.muted, top = 4)
            }
            key("Fertig", top = 12) { open("list") }
        }
    }

    private fun exportFailed(e: Throwable) {
        screen = "export_error"
        page {
            problem("Export gescheitert", "Es wurde nichts Halbes abgelegt. Die Aufzeichnung ist unverändert auf dem Karoo.",
                if (e is ExportException) "Die Dateien ließen sich nicht schreiben. Ist der Speicher voll?" else "Unerwarteter Fehler beim Schreiben.")
            key("Noch einmal versuchen", top = 12) { detailId?.let { id -> export(engine.store.detail(id).summary) } }
            key("Zurück", Key.SECOND) { open("detail") }
        }
    }

    // --- Strap ---

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        if (screen != "strap") return
        // after the second refusal Android does not ask any more, then only its own settings help
        val tapped = permissionTapped.also { permissionTapped = false }
        if (tapped && !search.permitted && permissions.none { shouldShowRequestPermissionRationale(it) }) startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        show()
    }

    private fun choose(address: String?) {
        app.prefs.strapAddress = address
        engine.applySettings()
        app.wake() // a ride may be waiting for this strap
        open("contact")
    }

    private fun LinearLayout.strap() {
        heading("Gurt wählen")
        if (engine.activeId != null) {
            text("Während der Aufzeichnung bleibt der Gurt: ${app.strapName}.", top = 6)
            return
        }
        shownBluetooth = app.bluetoothState
        when (shownBluetooth) {
            BluetoothState.NO_PERMISSION -> sheet {
                text("Für die Gurtsuche braucht die App das Bluetooth-Recht.")
                key("Recht geben") { permissionTapped = true; requestPermissions(search.permissions, 1) }
            }
            BluetoothState.SWITCHING_ON -> sheet {
                text("Bluetooth wird eingeschaltet …", 15f, bold = true)
                text("Einen Moment, es geht von selbst weiter.", top = 4)
            }
            BluetoothState.OFF -> sheet(R.drawable.paper_warn) {
                text("▲ Bluetooth ist aus", 15f, R.color.warn, bold = true)
                text("Der Karoo hat es nicht eingeschaltet. Prüfe erneut. Bleibt es aus, starte den Karoo neu.", top = 4)
                key("Erneut prüfen", Key.SECOND) { app.bluetooth.lost(); show() }
            }
            BluetoothState.READY -> {
                search.startOnce()
                text(if (search.running) "Suche läuft … ${search.found.size} gefunden" else "${search.found.size} gefunden", 12f, R.color.muted)
                for ((address, name) in search.found) {
                    val chosen = address == app.prefs.strapAddress
                    sheet(if (chosen) R.drawable.paper_chosen else R.drawable.paper) {
                        text(name, 15f, bold = true)
                        text(if (chosen) "✓ gewählt · EKG 130 Hz" else "EKG 130 Hz", 12f, R.color.muted)
                        key("Verbinden") { choose(address) }
                    }
                }
                if (!search.running && search.found.isEmpty()) sheet(R.drawable.paper_warn) {
                    text("▲ Kein Gurt gefunden", 15f, R.color.warn, bold = true)
                    text(if (search.failed) "Die Suche ließ sich nicht starten. Bluetooth aus- und wieder einschalten, dann noch einmal suchen."
                        else "Gurt anlegen und Elektroden anfeuchten, er schaltet erst am Körper ein. Andere gekoppelte Geräte trennen.", top = 4)
                    key("Noch einmal suchen", Key.SECOND) { search.start(); show() }
                }
            }
        }
        sheet(if (app.demo) R.drawable.paper_chosen else R.drawable.paper, top = 12) {
            row {
                addView(label(context, "Ohne Gurt ausprobieren", 14f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            }
            addView(stamp(context), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6); bottomMargin = dp(4) })
            text("Nachgespieltes Signal. Kein EKG von dir.", 12f, R.color.muted)
            key("Mit Beispieldaten prüfen", Key.SECOND) { choose(null) }
            key("Mit Forschungs-EKG prüfen", Key.SECOND) { choose(MITBIH) }
            text(MitBihSource.ATTRIBUTION, 10f, R.color.muted, top = 6)
        }
    }

    private fun LinearLayout.contact() {
        heading("Kontakt prüfen")
        text("${app.strapName} · ${if (engine.activeId == null) "noch keine Aufzeichnung" else "Aufzeichnung läuft"}", 12f, R.color.muted)
        if (app.demo) addView(stamp(context), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        val strip = StripView(context).apply { live = true }
        addView(strip, LinearLayout.LayoutParams(-1, dp(92)).apply { topMargin = dp(8); marginStart = -dp(10); marginEnd = -dp(10) })
        val scale = text("", 11f, R.color.muted, top = 3)
        lateinit var state: TextView
        lateinit var beats: TextView
        lateinit var hint: TextView
        sheet {
            state = text("", 19f, bold = true)
            beats = text("", 13f, top = 3)
            hint = text("", 12f, R.color.muted, top = 2)
        }
        key("Fertig", top = 12) { open("list") }
        key("Noch einmal prüfen", Key.SECOND) { if (!app.radioOn) app.bluetooth.lost(); engine.applySettings(); open("contact") }
        live = {
            val c = engine.contactState()
            val (name, color) = when (c) {
                ContactState.CHECKING -> "○ Wird geprüft …" to R.color.ink
                ContactState.GOOD -> "● Kontakt gut" to R.color.ok
                ContactState.POOR -> "▲ Kontakt schlecht" to R.color.warn
                ContactState.NONE -> "✕ Kein Signal" to R.color.rec
            }
            val radio = if (app.demo) BluetoothState.READY else app.bluetoothState
            state.text = when (radio) {
                BluetoothState.NO_PERMISSION -> "▲ Bluetooth-Recht fehlt"
                BluetoothState.SWITCHING_ON -> "Bluetooth wird eingeschaltet …"
                BluetoothState.OFF -> "▲ Bluetooth ist aus"
                BluetoothState.READY -> name
            }
            state.setTextColor(getColor(when (radio) {
                BluetoothState.NO_PERMISSION, BluetoothState.OFF -> R.color.warn
                BluetoothState.SWITCHING_ON -> R.color.ink // the colour of the contact before would read as an alarm
                BluetoothState.READY -> color
            }))
            val values = engine.recentSamples(10)
            beats.text = if (c == ContactState.GOOD && values.size >= 1300) "Herzschläge erkannt: ${countBeats(values, RATE)} in 10 s" else ""
            beats.visibility = if (beats.text.isEmpty()) View.GONE else View.VISIBLE
            hint.text = if (radio == BluetoothState.NO_PERMISSION) "Unter „Gurt“ auf „Recht geben“ tippen."
            else if (radio == BluetoothState.SWITCHING_ON) "Einen Moment, es geht von selbst weiter."
            else if (radio == BluetoothState.OFF) "Prüfe noch einmal. Bleibt es aus, starte den Karoo neu."
            else when (c) {
                ContactState.POOR -> "Gurt anfeuchten, fester anlegen, direkt auf die Haut."
                ContactState.NONE -> "Sitzt der Gurt am Körper? Ist er in der Nähe?"
                ContactState.CHECKING -> "Dauert etwa 10 Sekunden. Ruhig sitzen."
                ContactState.GOOD -> if (app.demo) "Nachgespielt, es ist kein Gurt verbunden." else "Der Gurt sitzt gut."
            }
            strip.show(engine.recentStrip(strip.count))
            scale.text = strip.scaleLabel()
        }
    }

    // --- Settings ---

    private fun LinearLayout.settings() {
        heading("Einstellungen")
        if (app.updates.available != null) version()
        iphone()
        text("Start der Aufzeichnung", 15f, bold = true, top = 14)
        if (engine.activeId != null) text("Änderungen gelten ab der nächsten Aufzeichnung.", 12f, R.color.warn, top = 2)
        for ((mode, title, sub) in listOf(
            Triple(StartMode.WITH_RIDE, "Mit der Fahrt", "Empfohlen. Nichts zu vergessen."),
            Triple(StartMode.MANUAL, "Von Hand", "Start und Stopp im EKG-Feld."),
        )) {
            val on = app.prefs.startMode == mode
            sheet(if (on) R.drawable.paper_chosen else R.drawable.paper) {
                isClickable = true
                setOnClickListener { app.prefs.startMode = mode; engine.applySettings(); show() }
                text((if (on) "◉ " else "○ ") + title, 14f, bold = true)
                text(sub, 12f, R.color.muted)
            }
        }
        sheet {
            toggle("Bei Pause von Hand anhalten", app.prefs.stopOnManualPause) { app.prefs.stopOnManualPause = it; engine.applySettings() }
            text("Auto-Pause (Ampel) hält nie an.", 12f, R.color.muted)
        }
        text("EKG-Feld", 15f, bold = true, top = 14)
        sheet {
            toggle("Kurve im großen Feld", app.prefs.curveInField) { app.prefs.curveInField = it; app.wake() }
            text("Alle 5 Sekunden ein neues Bild. Wie viel Akku das kostet, ist noch nicht gemessen.", 12f, R.color.muted)
        }
        sheet {
            text("Controller-Taste", 14f, bold = true)
            text("In den Karoo-Einstellungen eine Taste mit „EKG-Marker setzen“ belegen. Die Rundentaste markiert immer.", 12f, R.color.muted, top = 2)
        }
        if (app.updates.available == null) version()
        sheet {
            isClickable = true
            setOnClickListener { open("licenses") }
            text("Lizenzen und Quellen ›", 14f, bold = true)
        }
        text(NOT_MEDICAL, 11f, R.color.muted, top = 12)
    }

    private fun LinearLayout.iphone() {
        text("iPhone", 15f, bold = true, top = 10)
        val paired = app.transfer.pairing
        sheet {
            val lost = app.transfer.lost
            val unreadable = paired != null && app.transfer.keyUnreadable
            text(when {
                unreadable -> "iPhone nicht erreichbar"
                paired != null -> "✓ iPhone gekoppelt"
                lost != null -> "Kein iPhone gekoppelt"
                else -> "Noch kein iPhone gekoppelt"
            }, 14f, bold = true)
            if (unreadable) text("Der Karoo kann seinen Schlüssel gerade nicht lesen. Die Kopplung bleibt gespeichert. Karoo neu starten. Hilft das nicht, die Kopplung aufheben und neu koppeln.",
                13f, R.color.warn, bold = true, top = 2)
            val pending = pending()
            if (paired == null && lost != null) text(when (lost) {
                Lost.PHONE_NOT_SAVED -> "Das iPhone konnte die Kopplung nicht speichern. Am iPhone steht, was hilft. Danach hier neu koppeln."
                Lost.PHONE_ENDED -> "Am iPhone wurde die Kopplung aufgehoben."
                Lost.KEY_LOST -> "Der Karoo hat seinen Schlüssel für das iPhone verloren. Bitte neu koppeln."
            }, 13f, R.color.warn, bold = true, top = 2)
            if (paired == null) text("Nach dem Koppeln kommen alle Aufzeichnungen von selbst aufs iPhone, sobald beide Apps offen und im selben WLAN sind.", 12f, R.color.muted, top = 2)
            else {
                pair("seit", Format.date(paired.sinceMs))
                pair("zuletzt übertragen", app.prefs.lastSentMs.let { if (it == 0L) "noch nichts" else Format.moment(it, System.currentTimeMillis()) })
                pair("steht noch aus", if (pending == null) "…" else if (pending.isEmpty()) "nichts" else howMany(pending.size), last = true)
            }
            if (app.transfer.busy) {
                val stopped = engine.field().kind == FieldKind.STOPPED
                text(if (stopped) "✓ Aufzeichnung gestoppt" else "● Aufzeichnung läuft", 13f, if (stopped) R.color.ok else R.color.rec, bold = true, top = 4)
                text(if (stopped) "Übertragen wird, sobald sie sich nicht mehr fortsetzen lässt, also in höchstens 5 Minuten."
                    else "Übertragen wird erst danach, damit nichts die Aufzeichnung stört.", 12f)
            } else if (paired != null && !unreadable && !pending.isNullOrEmpty())
                text("Kommt, sobald EKG am iPhone offen ist und dort „Neue von selbst holen“ an ist.", 12f, R.color.muted, top = 2)
            if (paired == null) key("iPhone koppeln") { open("pair") }
            else key("Kopplung aufheben …", Key.SECOND) {
                ask("Kopplung aufheben?", "Kopplung aufheben", {
                    text("Neue Aufzeichnungen kommen dann nicht mehr von selbst aufs iPhone. Was schon dort ist, bleibt.", top = 6)
                }) { app.transfer.unpair { runOnUiThread { load() } } }
            }
        }
    }

    private fun LinearLayout.version() {
        text("Version", 15f, bold = true, top = 14)
        val release = app.updates.available
        sheet(if (release != null) R.drawable.paper_warn else R.drawable.paper) {
            if (release != null) {
                text("Neue Version ${release.version} verfügbar", 15f, R.color.warn, bold = true)
                release.notes?.let { text(it, 12f, top = 2) }
                text("Installieren: in der App-Verwaltung des Karoo aktualisieren. Die App nicht löschen: dabei gingen die Aufzeichnungen verloren.", 12f, R.color.muted, top = 4)
            }
            text("Installiert: ${BuildConfig.VERSION_NAME}", 13f, top = if (release != null) 4 else 0)
            if (app.updates.source.isEmpty()) return@sheet
            toggle("Nach neuen Versionen suchen", app.prefs.searchUpdates) { app.prefs.searchUpdates = it; app.updates.check(force = true); show() }
            text("Fragt höchstens alle 6 Stunden bei GitHub nach. Gesendet wird dabei nichts über dich oder dein EKG.", 12f, R.color.muted)
            app.updates.status()?.let { text(it, 12f, if (app.updates.error != null) R.color.warn else R.color.ink, top = 6) }
            if (app.prefs.searchUpdates) key("Jetzt suchen", Key.SECOND) { app.updates.check(force = true); show() }
        }
    }

    private fun LinearLayout.licenses() {
        addView(label(context, "‹ Einstellungen", 13f, bold = true).apply {
            minHeight = dp(36); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { open("settings") }
        })
        heading("Lizenzen und Quellen")
        for ((name, what) in listOf(
            "EKG ${BuildConfig.VERSION_NAME}" to "Freie Software unter der GNU Affero General Public License 3. Der Quelltext liegt auf GitHub: MagicalWig34653/ekg-karoo.",
            "karoo-ext" to "Schnittstelle zum Karoo von SRAM/Hammerhead, Apache-Lizenz 2.0.",
            "Forschungs-EKG" to MitBihSource.ATTRIBUTION,
            "ZXing" to "Zeichnet den QR-Code. Copyright ZXing authors, Apache-Lizenz 2.0.",
            "Schrift B612" to assets.open("licenses/B612-OFL.txt").bufferedReader().use { it.readText() },
        )) sheet {
            text(name, 14f, bold = true)
            text(what, 12f, R.color.muted, top = 2)
        }
    }

    // --- The curve during a ride ---

    /** The last six seconds on two strips of three, like in the field; no scrolling, everything on one page. */
    private fun curve(): View {
        val root = column(this).apply { setBackgroundColor(getColor(R.color.paper)) }
        lateinit var state: TextView
        lateinit var note: TextView
        root.column {
            setPadding(dp(7), dp(5), dp(7), dp(4))
            row {
                addView(label(context, "‹ Kurve", 17f, bold = true).apply {
                    minHeight = dp(34); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { finish() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(if (app.demo) stamp(context) else label(context, "letzte 6 s", 12f, bold = true))
            }
            row {
                state = label(context, "", 13f, bold = true)
                addView(state, LinearLayout.LayoutParams(0, -2, 1f))
                note = label(context, "", 12f, R.color.muted)
                addView(note)
            }
        }
        val older = StripView(this, Scale.FIELD)
        val newer = StripView(this, Scale.FIELD).apply { live = true }
        root.addView(older, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(View(this).apply { setBackgroundColor(getColor(R.color.ink)) }, LinearLayout.LayoutParams(-1, dp(1)))
        root.addView(newer, LinearLayout.LayoutParams(-1, 0, 1f))
        val below = column(this).apply { setBackgroundColor(getColor(R.color.desk)); setPadding(dp(7), dp(4), dp(7), dp(7)) }
        val values = below.text("", 11f, R.color.muted)
        val left = below.text("", 11f, R.color.muted)
        lateinit var stop: TextView
        val keys = below.keys(
            key(this, "■ STOPP", Key.SECOND) { stayOnCurve(); app.act("stop"); live?.invoke() }.also { stop = it },
            key(this, "Marker", Key.MARKER) { stayOnCurve(); engine.marker(MarkerSource.FIELD_TAP); live?.invoke() }, leftWeight = 0.7f, top = 5)
        root.addView(below)
        live = {
            val seconds = (curveUntil - System.currentTimeMillis() + 999) / 1000
            val f = engine.field()
            if (seconds <= 0 || f.kind == FieldKind.STOPPED) finish()
            left.text = "Die Seite schließt in $seconds s."
            val armed = f.kind == FieldKind.STOP_ARMED
            state.text = when {
                f.contact == ContactState.GOOD && !armed -> "● ${f.headline}"
                f.kind == FieldKind.POOR -> "▲ ${f.headline}"
                f.kind == FieldKind.STRAP_LOST -> "✕ ${f.headline}"
                else -> f.headline
            }
            state.setTextColor(getColor(when {
                armed -> R.color.ink
                f.kind == FieldKind.POOR -> R.color.warn
                f.kind == FieldKind.STRAP_LOST -> R.color.rec
                f.contact == ContactState.GOOD -> R.color.ok
                else -> R.color.ink
            }))
            note.text = f.elapsedMs?.let { Format.duration(it / 1000.0) } ?: ""
            val n = newer.count
            val both = engine.recentStrip(older.count + n)
            val split = maxOf(0, both.samples.size - n)
            older.show(ekg.core.Strip(both.samples.copyOfRange(0, split), both.markers.filter { it.first < split }))
            newer.show(ekg.core.Strip(both.samples.copyOfRange(split, both.samples.size), both.markers.filter { it.first >= split }.map { (at, i) -> at - split to i }))
            values.text = "${newer.scaleLabel()} · Lücken: ${f.gapText} · ${f.markerCount} Marker"
            keys.visibility = if (FieldAction.MARKER in f.actions) View.VISIBLE else View.GONE
            stop.text = if (armed) "■ Ja, stoppen" else "■ STOPP"
            val room = stop.layoutParams as LinearLayout.LayoutParams
            (if (armed) 1f else 0.7f).let { if (room.weight != it) { room.weight = it; stop.requestLayout() } }
            stop.setBackgroundResource(if (armed) R.drawable.key_alert else R.drawable.key_second)
            stop.setTextColor(getColor(if (armed) R.color.on_rec else R.color.ink))
        }
        return root
    }
}
