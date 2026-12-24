package de.ekgkaroo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import ekg.core.Format
import ekg.core.JournalContents
import ekg.core.Strip

/** How much paper one second and one millivolt take, in pixels. A small box is always 0.2 s wide. */
class Scale(val pxPerSec: Int, val pxPerMv: Int, private val mvPerBox: Int = 1) {
    val label: String get() = "0,2 s · 0,$mvPerBox mV"

    /**
     * The paper stays the same; if the peaks do not fit, one box stands for more: 0.1, 0.2 or 0.5 mV.
     * [above] and [below] are the pixels on both sides of the base line, the peaks are in µV.
     */
    fun fitting(peakUv: Int, dipUv: Int, above: Int, below: Int): Scale {
        val boxes = listOf(1, 2, 5)
        val box = boxes.firstOrNull { peakUv / 1000f * pxPerMv / it <= above && dipUv / 1000f * pxPerMv / it <= below } ?: boxes.last()
        return Scale(pxPerSec, pxPerMv, box)
    }

    fun y(uv: Int): Float = uv / 1000f * pxPerMv / mvPerBox

    companion object {
        /** The paper of the data field (res/drawable/grid): 3 s across the Karoo. */
        val FIELD = Scale(160, 100)
        /** 6 s across the Karoo. */
        val PAGE = Scale(80, 50)
    }
}

const val RATE = 130

/** Where a strip sits on its paper: the base line lies on a thick line, the resting value of the heart on the base line. */
class Placed(val strip: Strip, paper: Scale, height: Int) {
    val base = height * 3 / 4 / (paper.pxPerMv / 2) * (paper.pxPerMv / 2)
    private val real = strip.samples.filter { it != JournalContents.MISSING }.sorted()
    private val rest = if (real.isEmpty()) 0 else real[real.size / 2].toInt()
    val scale = if (real.isEmpty()) paper else paper.fitting(real.last() - rest, rest - real.first(), base - 2, height - base - 2)
    fun x(offset: Int) = offset * scale.pxPerSec / RATE.toFloat()
    fun y(value: Short) = base - scale.y(value - rest)
}

/** Ink, blank paper and pen marks of a strip. The colours come from the paints, so the field can tint each layer by theme. */
class StripPaint(density: Float) {
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * density; strokeJoin = Paint.Join.ROUND; color = Color.BLACK }
    val blank = Paint().apply { color = Color.BLACK }
    val dashes = Paint().apply { style = Paint.Style.STROKE; strokeWidth = density / 2; pathEffect = DashPathEffect(floatArrayOf(3 * density, 3 * density), 0f); color = Color.BLACK }
    val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; textAlign = Paint.Align.CENTER; color = Color.BLACK }
    val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.7f * density; strokeCap = Paint.Cap.ROUND; color = Color.BLACK }
    val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; textAlign = Paint.Align.CENTER; isFakeBoldText = true; color = Color.BLACK }
    private val radius = 8 * density
    private val path = Path()

    /** Nothing is invented: where values are missing, the line ends and begins again. */
    fun trace(canvas: Canvas, p: Placed) {
        path.rewind()
        var pen = false
        p.strip.samples.forEachIndexed { i, v ->
            if (v == JournalContents.MISSING) pen = false
            else if (pen) path.lineTo(p.x(i), p.y(v))
            else { path.moveTo(p.x(i), p.y(v)); pen = true }
        }
        canvas.drawPath(path, ink)
    }

    fun gaps(p: Placed): List<IntRange> {
        val out = ArrayList<IntRange>()
        val v = p.strip.samples
        var from = -1
        for (i in 0..v.size) {
            val missing = i < v.size && v[i] == JournalContents.MISSING
            if (missing && from < 0) from = i
            if (!missing && from >= 0) { out += from until i; from = -1 }
        }
        return out
    }

    /** Blank paper where the signal is missing. */
    fun blank(canvas: Canvas, p: Placed, gaps: List<IntRange>) {
        for (g in gaps) canvas.drawRect(p.x(g.first), 0f, p.x(g.last + 1), canvas.height.toFloat(), blank)
    }

    /** Dashed edges and, if there is room, how long the signal was missing. */
    fun gapNotes(canvas: Canvas, p: Placed, gaps: List<IntRange>) {
        for (g in gaps) {
            val a = p.x(g.first)
            val b = p.x(g.last + 1)
            if (g.first > 0) canvas.drawLine(a, 0f, a, canvas.height.toFloat(), dashes)
            if (g.last < p.strip.samples.size - 1) canvas.drawLine(b, 0f, b, canvas.height.toFloat(), dashes)
            // how long is only known if both ends are on the paper
            val whole = g.first > 0 && g.last < p.strip.samples.size - 1 && g.count() >= RATE
            val text = if (whole) "kein Signal ${Format.short(g.count() / RATE.toDouble())}" else "kein Signal"
            if (b - a > note.measureText(text) * 1.2f) canvas.drawText(text, (a + b) / 2, canvas.height / 2f, note)
        }
    }

    /** Marks like drawn by hand: a line, and the number in a circle ([numbers] off: line only, for small strips). */
    fun marks(canvas: Canvas, p: Placed, numbers: Boolean = true) {
        val h = canvas.height.toFloat()
        for ((offset, n) in p.strip.markers) {
            val x = p.x(offset)
            path.rewind()
            path.moveTo(x, if (numbers) radius * 2 + pen.strokeWidth * 1.5f else h * 0.05f)
            path.quadTo(x + pen.strokeWidth / 2, h / 2, x - pen.strokeWidth / 2, h * 0.97f)
            canvas.drawPath(path, pen)
            if (!numbers) continue
            // stays on the paper at both ends
            val cx = x.coerceIn(radius + pen.strokeWidth, canvas.width - radius - pen.strokeWidth)
            canvas.drawCircle(cx, radius + pen.strokeWidth, radius, pen)
            canvas.drawText("$n", cx, radius + pen.strokeWidth - (number.ascent() + number.descent()) / 2, number)
        }
    }
}

/** The strip in the data field: layers without colour (one byte per pixel), tinted by the layout. Null layers are empty. */
class FieldStrip(strip: Strip, private val width: Int, private val height: Int, density: Float) {
    private val paint = StripPaint(density)
    private val placed = Placed(strip, Scale.FIELD, height)
    private val gaps = paint.gaps(placed)
    val label = placed.scale.label
    private fun layer(draw: (Canvas) -> Unit): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8).also { draw(Canvas(it)) }

    val trace = layer { paint.trace(it, placed); paint.gapNotes(it, placed, gaps) }
    val blank = if (gaps.isEmpty()) null else layer { paint.blank(it, placed, gaps) }
    val marks = if (strip.markers.isEmpty()) null else layer { paint.marks(it, placed) }
}
