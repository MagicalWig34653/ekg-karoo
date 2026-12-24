package de.ekgkaroo

import android.app.Activity
import android.content.ContextWrapper
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView

/**
 * Debug only: the emulator has no ride page of the Karoo. This page shows the real RemoteViews of the data field in the
 * size of a Karoo field (full width, a quarter or half of 800 px).
 */
class FieldHostActivity : Activity() {
    private lateinit var box: FrameLayout
    private lateinit var caption: TextView
    /** The ride page is another app: it may load our layouts, colours and drawables, but not our fonts. */
    private val stranger by lazy {
        object : ContextWrapper(this) { override fun getPackageName() = "io.hammerhead.rideapp" }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.desk)); setPadding(0, 8, 0, 8) }
        caption = TextView(this).apply { textSize = 11f; setPadding(12, 0, 0, 6); setTextColor(getColor(R.color.muted)) }
        box = FrameLayout(this)
        page.addView(caption)
        page.addView(box, LinearLayout.LayoutParams(-1, 200))
        setContentView(page)
    }

    fun showField(views: RemoteViews, big: Boolean) {
        caption.text = "Emulator · nur das EKG-Feld, " + if (big) "halbe Höhe" else "ein Viertel hoch"
        box.layoutParams = box.layoutParams.apply { height = if (big) 400 else 200 }
        box.removeAllViews()
        box.addView(views.apply(stranger, box))
    }
}
