package de.ekgkaroo

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import ekg.core.FieldKind
import ekg.core.Format
import ekg.core.RecordingSummary
import ekg.transfer.QrCode
import ekg.transfer.TransferEvent

/** The phone comes back by itself within this time, otherwise the connection counts as lost. */
private const val BACK_MS = 3_000L
/** So long without a word although the phone has not hung up: it is out of reach. */
private const val SILENT_MS = 15_000L

/**
 * What the page with the QR code is doing: for one recording ([id]), or for pairing (null). Everything here runs on the main
 * thread. [changed] says whether the page looks different now (true) or only its numbers.
 */
class Handover(private val app: App, val id: String?, private val changed: (Boolean) -> Unit) {
    enum class Step { ASKING, CODE, SENDING, DONE, LOST, TIME_UP, EXPIRED, NO_WIFI, RECORDING, FAILED }

    var step = Step.ASKING
        private set
    /** The last one shown. */
    var code: QrCode? = null
        private set
    /** The code before was for another Wi-Fi. */
    var moved = false
        private set
    /** Of the recording that is on its way, null = none right now. */
    var progress: TransferEvent.Progress? = null
        private set
    /** Recordings that the phone has got and checked. */
    var arrived = 0
        private set
    /** A phone has tried the code on the screen and has not got in. */
    var knocked = false
        private set
    private var endMs = 0L
    private var heardMs = 0L
    private var hungUp = false
    private var asked = 0
    private val main = Handler(Looper.getMainLooper())

    val percent: Int get() = progress?.run { (sent * 100 / size).toInt() } ?: 0
    val remainingMs: Long get() = maxOf(0, endMs - SystemClock.elapsedRealtime())
    /** The screen may not go dark: that would close the app, and with it the transfer. */
    val needsScreen: Boolean get() = step == Step.ASKING || step == Step.CODE || step == Step.SENDING

    /** A new QR code. */
    fun ask() {
        val mine = ++asked
        go(Step.ASKING)
        val answer: (QrCode?) -> Unit = { main.post { if (mine == asked) show(it) } }
        if (id == null) app.transfer.showPairing(answer) else app.transfer.showOne(id, answer)
    }

    private fun show(qr: QrCode?) {
        if (qr == null) return go(when {
            app.transfer.busy -> Step.RECORDING
            !app.transfer.hasWifi -> Step.NO_WIFI
            else -> Step.FAILED
        })
        moved = code?.let { it.address != qr.address } ?: false
        code = qr
        endMs = SystemClock.elapsedRealtime() + app.transfer.validMs
        progress = null
        knocked = false
        go(Step.CODE)
    }

    /** The page is left: the code is worth nothing any more. */
    fun leave() { asked++; app.transfer.hideCode() }

    /** The app was away and has closed the transfer meanwhile; perhaps to change the Wi-Fi. */
    fun returned() = when (step) {
        Step.ASKING, Step.CODE, Step.NO_WIFI, Step.RECORDING -> ask()
        Step.SENDING -> broken()
        else -> Unit
    }

    /** About twice a second while the page is there. */
    fun tick() {
        if (step == Step.NO_WIFI && app.transfer.hasWifi || step == Step.RECORDING && !app.transfer.busy) ask()
        // a Wi-Fi that goes loses its address before Android reports it, and no code can be made just then
        if (step == Step.FAILED && !app.transfer.hasWifi) go(Step.NO_WIFI)
        if (step == Step.SENDING && SystemClock.elapsedRealtime() - heardMs > if (hungUp) BACK_MS else SILENT_MS) broken()
    }

    /** [byCode]: from the phone that has used the QR code, not from the paired one that comes by itself. */
    fun on(e: TransferEvent, byCode: Boolean) {
        // once paired here, the phone goes on without the code
        if (!byCode && (id != null || step != Step.SENDING && step != Step.DONE)) return
        heardMs = SystemClock.elapsedRealtime()
        when (e) {
            is TransferEvent.Connected -> { hungUp = false; if (step != Step.DONE) go(Step.SENDING) }
            is TransferEvent.Progress -> { progress = e; if (step != Step.DONE) go(Step.SENDING) }
            is TransferEvent.Received -> { arrived++; progress = null; if (id != null) go(Step.DONE) else changed(true) }
            is TransferEvent.Left -> { hungUp = true; if (id == null && step == Step.SENDING && progress == null) broken() }
            is TransferEvent.Closed -> when {
                step == Step.CODE && e.reason == TransferEvent.Reason.EXPIRED -> go(Step.EXPIRED)
                step == Step.CODE -> ask() // another Wi-Fi, none at all, or a recording has begun
                step == Step.SENDING && e.reason == TransferEvent.Reason.EXPIRED -> go(Step.TIME_UP)
                step == Step.SENDING -> broken()
            }
            is TransferEvent.Unpaired -> Unit // the page is left
            is TransferEvent.NotIn -> knocked = true
        }
    }

    /** The phone is gone. Once paired, it comes back without a QR code. */
    private fun broken() {
        val next = when { id == null -> Step.DONE; app.transfer.busy -> Step.RECORDING; else -> Step.LOST }
        if (next != Step.LOST) app.transfer.hideCode()
        go(next)
    }

    private fun go(next: Step) {
        val new = step != next
        step = next
        changed(new)
    }
}

/**
 * The page for [h]. [find] knows the recordings, [pending] is how many the paired phone does not have yet.
 * Returns what brings the numbers up to date.
 */
fun LinearLayout.handoverPage(h: Handover, find: (String) -> RecordingSummary?, pending: Int, back: () -> Unit, done: () -> Unit): () -> Unit {
    val pairing = h.id == null
    val one = h.id?.let(find)?.let { "${Format.day(it.startEpochMs, System.currentTimeMillis())} · ${Format.duration(it.durationSec)}" } ?: ""
    var live = {}
    when (h.step) {
        Handover.Step.ASKING, Handover.Step.CODE -> {
            heading(if (pairing) "iPhone koppeln" else "Ans iPhone übertragen")
            text(if (!pairing) "nur diese: $one" else if (h.moved) "neuer Code für das neue WLAN" else "nur einmal nötig", 12f, R.color.muted)
            val shown = h.code.takeIf { h.step == Handover.Step.CODE }
            val height = context.dp(224)
            addView(ImageView(context).apply {
                setBackgroundResource(R.drawable.qr)
                if (shown != null) {
                    setImageBitmap(picture(shown.text(), resources.displayMetrics.widthPixels - 2 * context.dp(10), height))
                    contentDescription = "QR-Code für das iPhone"
                }
            }, LinearLayout.LayoutParams(-1, height).apply { topMargin = context.dp(6) })
            lateinit var bar: ProgressBar
            lateinit var left: TextView
            row(4) {
                bar = bar(context, R.color.ink).also { it.max = 1000; addView(it, LinearLayout.LayoutParams(0, context.dp(16), 1f)) }
                left = label(context, "Code wird erstellt …", 13f, bold = true)
                addView(left, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(8) })
            }
            text("Am iPhone in EKG: „Aufzeichnungen“, oben links „Karoo“, dann scannen.", 12f, top = 2)
            key("Abbrechen", Key.SECOND) { back() }
            if (shown != null) live = {
                bar.progress = (h.remainingMs * 1000 / (context.applicationContext as App).transfer.validMs).toInt()
                left.text = "gilt noch ${Format.short(h.remainingMs / 1000.0)}"
            }
        }
        Handover.Step.SENDING -> {
            heading("Übertragung läuft …")
            lateinit var percent: TextView
            lateinit var bar: ProgressBar
            lateinit var what: TextView
            sheet {
                percent = text("", 19f, bold = true)
                bar = bar(context, R.color.pen).also { addView(it, LinearLayout.LayoutParams(-1, context.dp(16))) }
                what = text("")
            }
            text("Bitte beide Apps offen lassen. Bricht die Verbindung ab, geht es danach an derselben Stelle weiter.", top = 10)
            // once paired, leaving the page does not stop anything
            key(if (pairing) "Zurück" else "Abbrechen", Key.SECOND, top = 12) { back() }
            live = {
                val p = h.progress
                percent.text = "${h.percent} % fertig"
                bar.progress = h.percent
                what.text = when {
                    p != null -> (find(p.id)?.let { Format.day(it.startEpochMs, System.currentTimeMillis()) + " · " } ?: "") + Format.part(p.sent, p.size)
                    pairing -> "Gekoppelt. Jetzt kommen die Aufzeichnungen."
                    else -> one
                }
            }
        }
        Handover.Step.DONE -> if (pairing) {
            heading("Gekoppelt")
            if (h.arrived > 0 || pending > 0) sheet {
                if (h.arrived > 0) {
                    text("${howMany(h.arrived)} übertragen", 14f, bold = true)
                    text("✓ vollständig angekommen und geprüft", 13f, R.color.ok, bold = true, top = 2)
                    text(if (h.arrived == 1) "Auf dem Karoo bleibt sie, bis du sie löschst." else "Auf dem Karoo bleiben sie, bis du sie löschst.", 12f, R.color.muted, top = 2)
                }
                if (pending > 0) pair("steht noch aus", howMany(pending), last = true)
            }
            sheet { text("Neue kommen ab jetzt von selbst aufs iPhone, sobald beide Apps offen und im selben WLAN sind.") }
            key("Fertig", top = 12) { done() }
        } else {
            heading("Übertragen")
            text("✓ vollständig angekommen und geprüft", 13f, R.color.ok, bold = true, top = 2)
            sheet {
                text(one, 14f, bold = true)
                text("ist jetzt auch auf dem iPhone. Auf dem Karoo bleibt sie, bis du sie löschst.", top = 2)
            }
            key("Fertig", top = 12) { done() }
        }
        Handover.Step.LOST, Handover.Step.TIME_UP -> {
            if (h.step == Handover.Step.LOST) problem("Unterbrochen", "Die Verbindung zum iPhone ist weg.", "Sind beide Apps offen und im selben WLAN?")
            else problem("Zeit abgelaufen", "Die 5 Minuten sind um.", "Länger bleibt die Übertragung zu deiner Sicherheit nicht offen.")
            sheet {
                text(one, 14f, bold = true)
                text(if (h.percent > 0) "${h.percent} % sind schon auf dem iPhone. Der Rest fehlt noch, verloren ist nichts."
                    else "Auf dem iPhone ist noch nichts, verloren ist nichts.", top = 2)
            }
            text(if (h.percent > 0) "Mit einem neuen Code geht es an derselben Stelle weiter." else "Mit einem neuen Code kannst du es noch einmal versuchen.", top = 8)
            key("Neuen Code zeigen", top = 10) { h.ask() }
            key("Zurück", Key.SECOND) { back() }
        }
        Handover.Step.EXPIRED -> {
            if (h.knocked) problem("Code abgelaufen", "Ein iPhone hat sich gemeldet, kam aber nicht durch.", "Am iPhone steht, woran es lag.",
                "Danach hier einen neuen Code zeigen und noch einmal scannen.")
            else problem("Code abgelaufen", "In 5 Minuten hat sich kein iPhone gemeldet.", "Sind beide im selben WLAN? Gast-WLANs trennen Geräte oft voneinander.",
                "Dann hilft der Persönliche Hotspot des iPhones: einschalten, den Karoo damit verbinden, dann einen neuen Code zeigen.")
            key("Neuen Code zeigen", top = 12) { h.ask() }
            key("Zurück", Key.SECOND) { back() }
        }
        Handover.Step.NO_WIFI -> {
            problem("Kein WLAN", "Der Karoo ist mit keinem WLAN verbunden.", "Nimm das WLAN, in dem auch das iPhone ist. Unterwegs geht der Persönliche Hotspot des iPhones.",
                "Ganz ohne WLAN: exportieren und per USB-C am Rechner holen.")
            key("Noch einmal versuchen", top = 12) { h.ask() }
            key("Zurück", Key.SECOND) { back() }
        }
        Handover.Step.FAILED -> {
            problem("Kein Code möglich", "Der Karoo konnte keinen QR-Code erstellen.", "Versuche es noch einmal. Hilft das nicht, starte den Karoo neu.")
            key("Noch einmal versuchen", top = 12) { h.ask() }
            key("Zurück", Key.SECOND) { back() }
        }
        Handover.Step.RECORDING -> {
            heading(if (pairing) "Koppeln geht erst danach" else "Übertragen geht erst danach")
            sheet {
                if ((context.applicationContext as App).engine.field().kind == FieldKind.STOPPED) {
                    text("✓ Aufzeichnung gestoppt", 14f, R.color.ok, bold = true)
                    text("Du kannst sie noch bis zu 5 Minuten lang fortsetzen. So lange überträgt der Karoo nichts.", top = 4)
                    text("Danach erscheint hier der QR-Code.", top = 6)
                } else {
                    text("● Aufzeichnung läuft", 14f, R.color.rec, bold = true)
                    text("Damit nichts sie stört, überträgt der Karoo währenddessen nichts.", top = 4)
                    text("Beende die Aufzeichnung und tippe dann noch einmal auf „${if (pairing) "iPhone koppeln" else "Ans iPhone übertragen"}“.", top = 6)
                }
            }
            key("Zurück", Key.SECOND, top = 12) { back() }
        }
    }
    return live
}

/** `1 Aufzeichnung`, `3 Aufzeichnungen` */
fun howMany(n: Int) = if (n == 1) "1 Aufzeichnung" else "$n Aufzeichnungen"

/** Every module gets the same whole number of pixels, with a white edge around it. */
private fun picture(text: String, width: Int, height: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, height, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
    val pixels = IntArray(m.width * m.height) { if (m[it % m.width, it / m.width]) Color.BLACK else Color.TRANSPARENT }
    return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
}
