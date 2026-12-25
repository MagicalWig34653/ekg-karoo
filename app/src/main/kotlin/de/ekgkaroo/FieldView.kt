package de.ekgkaroo

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import ekg.core.Format
import ekg.core.ContactState
import ekg.core.Field
import ekg.core.FieldAction
import ekg.core.FieldKind

/** The data field as RemoteViews: decides what is visible. Colours live in the layout, so light and dark follow the Karoo. */
object FieldView {
    private val KEYS = mapOf(
        R.id.start to "start", R.id.stop to "stop", R.id.stop_confirm to "stop",
        R.id.marker to "marker", R.id.resume to "resume", R.id.storage_ok to "storage_ok",
    )

    /** In these states values arrive, so there is a curve to show. */
    fun hasCurve(f: Field) = f.elapsedMs != null && f.kind !in listOf(FieldKind.STRAP_LOST, FieldKind.MANUAL_PAUSE, FieldKind.RESTING)

    fun render(context: Context, f: Field, big: Boolean, demo: Boolean, strip: FieldStrip? = null): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.field)
        fun show(id: Int, on: Boolean) = v.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
        fun text(id: Int, s: String?) { show(id, !s.isNullOrEmpty()); if (s != null) v.setTextViewText(id, s) }

        val recording = f.elapsedMs != null
        val lost = f.kind == FieldKind.STRAP_LOST
        val poor = f.kind == FieldKind.POOR
        val armed = f.kind == FieldKind.STOP_ARMED
        val warning = f.storageWarning
        val trouble = lost || poor || warning != null
        show(R.id.edge, !trouble)
        show(R.id.edge_warn, trouble)

        show(R.id.dot, recording)
        show(R.id.clock, recording)
        f.elapsedMs?.let { clock(v, R.id.clock, SystemClock.elapsedRealtime() - it, if (it < 3_600_000) "0:%s" else "%s") }
        text(R.id.title, f.title.takeIf { !recording })
        show(R.id.stamp, demo)
        show(R.id.curve, recording)

        // small field: the storage warning takes the place of the two lines below the clock
        val crowded = !big && warning != null
        val calm = f.kind == FieldKind.RUNNING || f.kind == FieldKind.AUTO_PAUSE || f.kind == FieldKind.STOPPED
        val mark = when {
            armed || f.kind == FieldKind.OFF -> ""
            f.kind == FieldKind.MANUAL_PAUSE || f.kind == FieldKind.RESTING -> "‖ "
            lost -> "✕ "
            poor -> "▲ "
            f.kind == FieldKind.STOPPED -> "✓ "
            f.contact == ContactState.GOOD -> "● "
            else -> "○ "
        }
        show(R.id.headline_row, !crowded)
        val headline = mark + f.headline
        text(R.id.headline_ok, headline.takeIf { calm })
        text(R.id.headline_warn, headline.takeIf { poor })
        text(R.id.headline_rec, headline.takeIf { lost })
        text(R.id.headline, headline.takeIf { !calm && !poor && !lost })
        val lines = big && strip == null && f.kind != FieldKind.OFF // they say it as well
        text(R.id.saved_note, f.savedSteady.takeIf { !lines && (calm && recording || poor) })
        text(R.id.detail, when {
            crowded || f.resumeMs != null -> null
            // small: one short line, otherwise the keys would leave the field
            !big && lost -> "Verbinde neu · Lücken ${f.gapText}"
            else -> f.detail
        })
        v.setInt(R.id.detail, "setMaxLines", if (big) 3 else 1)
        show(R.id.countdown, f.resumeMs != null)
        f.resumeMs?.let {
            v.setChronometerCountDown(R.id.countdown, true)
            clock(v, R.id.countdown, SystemClock.elapsedRealtime() + it, "Noch %s min: gleiche Aufzeichnung.")
        }

        show(R.id.storage, warning != null)
        if (warning != null) v.setTextViewText(R.id.storage_text, "▲ $warning Die Aufzeichnung läuft weiter.")

        show(R.id.strip, strip != null)
        if (strip != null) {
            fun layer(id: Int, b: android.graphics.Bitmap?) { show(id, b != null); if (b != null) v.setImageViewBitmap(id, b) }
            layer(R.id.trace, strip.trace)
            layer(R.id.blank, strip.blank)
            layer(R.id.marks, strip.marks)
            v.setTextViewText(R.id.scale, strip.label)
        }
        rows(lines, f, ::show, ::text)

        val a = f.actions
        show(R.id.keys, a.isNotEmpty())
        show(R.id.start, FieldAction.START in a)
        show(R.id.stop, FieldAction.STOP in a && !armed)
        show(R.id.stop_confirm, FieldAction.STOP in a && armed)
        show(R.id.key_gap, FieldAction.MARKER in a)
        show(R.id.marker, FieldAction.MARKER in a)
        show(R.id.resume, FieldAction.RESUME in a)

        for ((id, action) in KEYS) v.setOnClickPendingIntent(id, broadcast(context, action))
        // the whole head and the strip open the page, two words alone are hard to hit on a ride
        if (recording) for (id in listOf(R.id.head, R.id.strip, R.id.rows)) v.setOnClickPendingIntent(id, openCurve(context))
        return v
    }

    private fun rows(on: Boolean, f: Field, show: (Int, Boolean) -> Unit, text: (Int, String?) -> Unit) {
        show(R.id.rows, on)
        if (!on) return
        val recording = f.elapsedMs != null
        val saving = recording && f.storageWarning == null
        for (id in listOf(R.id.line_saved, R.id.saved_row)) show(id, saving)
        // without a signal there is nothing to save; with a write error the warning above says it
        text(R.id.saved, f.savedIntervalSec?.let { "alle $it s" } ?: "noch nicht")
        text(R.id.saved_warn, "nichts, kein Signal".takeIf { f.savedSteady == null })
        if (f.savedSteady == null) show(R.id.saved, false)
        text(R.id.gaps, f.gapText.takeIf { f.gapCount == 0 })
        text(R.id.gaps_warn, f.gapText.takeIf { f.gapCount > 0 })
        for (id in listOf(R.id.line_battery, R.id.battery_row)) show(id, recording)
        text(R.id.battery, f.batteryText)
        val last = f.lastMarkerSec?.let { " · letzter bei ${Format.short(it)}" } ?: ""
        text(R.id.markers, if (f.markerCount == 0) "keine" else "${f.markerCount}$last")
    }

    /** Runs in the Karoo by itself, so the field needs no new drawing every second. */
    private fun clock(v: RemoteViews, id: Int, base: Long, format: String) = v.setChronometer(id, base, format, true)

    private fun openCurve(context: Context) = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).putExtra("screen", "curve").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun broadcast(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
