package de.ekgkaroo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Kleine Bausteine für die Seiten; alle Farben aus den Ressourcen, damit hell und dunkel passen. */
fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun LinearLayout.gap(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(top) }

fun LinearLayout.text(s: CharSequence, size: Float = 13f, color: Int = R.color.text, bold: Boolean = false, top: Int = 0, center: Boolean = false) =
    TextView(context).also {
        it.text = s
        it.textSize = size
        it.setTextColor(context.getColor(color))
        if (bold) it.typeface = Typeface.DEFAULT_BOLD
        if (center) it.gravity = Gravity.CENTER
        addView(it, gap(top))
    }

fun LinearLayout.card(background: Int = R.drawable.card, top: Int = 8, content: LinearLayout.() -> Unit) =
    LinearLayout(context).also {
        it.orientation = LinearLayout.VERTICAL
        it.setBackgroundResource(background)
        it.setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
        addView(it, gap(top))
        it.content()
    }

/** Zeile „Bezeichnung … Wert“. */
fun LinearLayout.pair(label: String, value: String, color: Int = R.color.text, top: Int = 4) {
    val row = LinearLayout(context)
    row.addView(TextView(context).apply { text = label; textSize = 12f; setTextColor(context.getColor(R.color.muted)) },
        LinearLayout.LayoutParams(0, -2, 1f))
    row.addView(TextView(context).apply { text = value; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(context.getColor(color)) })
    addView(row, gap(top))
}

enum class Button(val background: Int, val color: Int) {
    PRIMARY(R.drawable.btn_primary, R.color.on_primary),
    SECONDARY(R.drawable.btn_secondary, R.color.text),
    DANGER(R.drawable.btn_danger, R.color.danger),
}

fun LinearLayout.button(label: String, kind: Button = Button.PRIMARY, top: Int = 8, onClick: () -> Unit) =
    TextView(context).also {
        it.text = label
        it.textSize = 15f
        it.typeface = Typeface.DEFAULT_BOLD
        it.gravity = Gravity.CENTER
        it.setTextColor(context.getColor(kind.color))
        it.setBackgroundResource(kind.background)
        it.minHeight = context.dp(44)
        it.setPadding(context.dp(8), context.dp(6), context.dp(8), context.dp(6))
        it.isClickable = true
        it.isFocusable = true
        it.setOnClickListener { onClick() }
        addView(it, gap(top))
    }

/** Kurve der letzten Werte, nur zum Nachschauen, ob Signal ankommt. */
class TraceView(context: Context, private val source: () -> ShortArray) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * resources.displayMetrics.density
        strokeJoin = Paint.Join.ROUND
        color = context.getColor(R.color.good)
    }

    override fun onDraw(canvas: Canvas) {
        val v = source()
        if (v.size < 2) return
        val max = v.max().toFloat()
        val min = v.min().toFloat()
        val span = maxOf(max - min, 500f)
        val path = Path()
        v.forEachIndexed { i, s ->
            val x = i * width / (v.size - 1f)
            val y = height - 4 - (s - min) / span * (height - 8)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, paint)
    }
}
