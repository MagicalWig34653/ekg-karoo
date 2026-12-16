package de.ekgkaroo

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import ekg.core.ContactState
import ekg.core.Field
import ekg.core.FieldAction
import ekg.core.FieldKind

/** Das Datenfeld als RemoteViews. Farben stehen im Layout, damit hell/dunkel der Anzeige des Karoo folgt. */
object FieldView {
    private val BUTTONS = mapOf(
        R.id.start to "start", R.id.stop to "stop", R.id.stop_confirm to "stop",
        R.id.marker to "marker", R.id.resume to "resume", R.id.storage_ok to "storage_ok",
    )

    fun render(context: Context, f: Field, big: Boolean, demo: Boolean): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.field)
        fun show(id: Int, on: Boolean) = v.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
        fun text(id: Int, s: String?) { show(id, !s.isNullOrEmpty()); if (s != null) v.setTextViewText(id, s) }

        val recording = f.kind != FieldKind.OFF && f.kind != FieldKind.STOPPED
        val trouble = f.kind in setOf(FieldKind.POOR, FieldKind.STRAP_LOST, FieldKind.STOPPED, FieldKind.MANUAL_PAUSE)
        v.setInt(R.id.field_root, "setBackgroundResource", when {
            f.kind == FieldKind.STOP_ARMED -> R.drawable.card_alert
            trouble || f.storageWarning != null -> R.drawable.card_warn
            recording -> R.drawable.card_rec
            else -> R.drawable.card
        })
        show(R.id.dot, recording)
        text(R.id.title, when {
            f.kind == FieldKind.STOPPED -> "■ ${f.title}"
            else -> f.title
        })
        show(R.id.source, demo)
        show(R.id.curve, recording)

        // In den kleinen Größen ist für eine Speicherwarnung nur Platz, wenn die Unterzeile weicht.
        val warning = f.storageWarning
        val line = if (f.kind == FieldKind.OFF) null else f.headline
        val bars = when (f.contact.takeIf { f.kind != FieldKind.STOP_ARMED && f.kind != FieldKind.CHECKING }) { ContactState.GOOD -> "▂▄▆█ "; ContactState.POOR -> "▂ "; else -> "" }
        val crowded = !big && warning != null
        val good = f.contact == ContactState.GOOD && (f.kind == FieldKind.RUNNING || f.kind == FieldKind.AUTO_PAUSE) || f.kind == FieldKind.STOPPED
        val warn = f.kind == FieldKind.POOR || f.kind == FieldKind.STRAP_LOST
        val headline = if (line == null) null else bars + line +
            if (!big && f.kind == FieldKind.RUNNING && f.savedText != null) " · ${f.savedText}" else ""
        text(R.id.headline, headline.takeIf { !good && !warn && !crowded })
        text(R.id.headline_good, headline.takeIf { good && !crowded })
        text(R.id.headline_warn, headline.takeIf { warn && !crowded })
        text(R.id.detail, when {
            f.kind == FieldKind.OFF -> f.headline
            big -> f.detail
            // klein: höchstens eine kurze Zeile, sonst rutschen die Tasten aus dem Feld
            warning != null -> null
            f.kind == FieldKind.STRAP_LOST -> "Verbinde neu · Lücken ${f.gapText}"
            f.kind == FieldKind.STOP_ARMED -> "Ohne zweites Tippen läuft sie weiter."
            // STOPPED: f.detail nennt die Restzeit
            f.kind == FieldKind.CHECKING -> "Gesichert wird schon."
            else -> f.detail
        })

        val rows = big && recording && f.kind != FieldKind.STRAP_LOST || big && f.kind == FieldKind.STRAP_LOST
        show(R.id.saved_row, rows && warning == null)
        show(R.id.gaps_row, rows)
        show(R.id.battery_row, rows)
        text(R.id.battery, f.batteryText)
        val saved = f.savedText?.removePrefix("gesichert ")
        val written = saved?.startsWith("vor") == true
        text(R.id.saved, saved.takeIf { written }?.let { "$it ✓" })
        text(R.id.saved_wait, saved.takeIf { !written }?.let { "noch nicht" })
        text(R.id.gaps, f.gapText.takeIf { it == "keine" })
        text(R.id.gaps_warn, f.gapText.takeIf { it != "keine" })

        show(R.id.storage, warning != null)
        if (warning != null) v.setTextViewText(R.id.storage_text, "⚠ $warning Die Aufzeichnung läuft weiter.")

        val a = f.actions
        val armed = f.kind == FieldKind.STOP_ARMED
        show(R.id.start, FieldAction.START in a)
        show(R.id.stop, FieldAction.STOP in a && !armed)
        show(R.id.stop_confirm, FieldAction.STOP in a && armed)
        show(R.id.button_gap, FieldAction.MARKER in a)
        show(R.id.marker, FieldAction.MARKER in a)
        show(R.id.resume, FieldAction.RESUME in a)
        text(R.id.markers, f.markerText.takeIf { big && recording && warning == null })

        for ((id, action) in BUTTONS) v.setOnClickPendingIntent(id, broadcast(context, action))
        v.setOnClickPendingIntent(R.id.curve, PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).putExtra("screen", "preview").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ))
        return v
    }

    private fun broadcast(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
