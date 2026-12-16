package de.ekgkaroo

import android.app.Activity
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView

/**
 * Nur Debug: Auf dem Emulator gibt es keine Karoo-Fahrtseite. Diese Seite spannt die echten RemoteViews des
 * Datenfelds in den Maßen eines Karoo auf (volle Breite, ein Viertel bzw. die Hälfte von 800 px).
 */
class FieldHostActivity : Activity() {
    private lateinit var box: FrameLayout
    private lateinit var caption: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)); setPadding(8, 8, 8, 8) }
        caption = TextView(this).apply { textSize = 11f; setTextColor(getColor(R.color.muted)) }
        box = FrameLayout(this)
        page.addView(caption)
        page.addView(box, LinearLayout.LayoutParams(-1, 200))
        setContentView(page)
    }

    fun showField(views: RemoteViews, big: Boolean) {
        caption.text = "Emulator · nur das EKG-Feld, " + if (big) "halbe Höhe" else "ein Viertel hoch"
        box.layoutParams = box.layoutParams.apply { height = if (big) 400 else 200 }
        box.removeAllViews()
        box.addView(views.apply(this, box))
    }
}
