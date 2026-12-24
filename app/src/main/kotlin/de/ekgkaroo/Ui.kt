package de.ekgkaroo

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import ekg.core.JournalContents
import ekg.core.Strip
import kotlin.math.abs

/** Building blocks of the pages. All colours come from the resources, so light and dark both fit. */
fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun Context.font(bold: Boolean): Typeface = resources.getFont(if (bold) R.font.b612_bold else R.font.b612_regular)

fun gap(context: Context, top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(top) }

/** The strips reach the edge of the page and the stamp lies askew, so nothing here cuts off what sticks out. */
private fun LinearLayout.open() { clipChildren = false; clipToPadding = false }

fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; open() }

fun LinearLayout.text(s: CharSequence, size: Float = 13f, color: Int = R.color.ink, bold: Boolean = false, top: Int = 0) =
    label(context, s, size, color, bold).also { addView(it, gap(context, top)) }

fun label(context: Context, s: CharSequence, size: Float, color: Int = R.color.ink, bold: Boolean = false) = TextView(context).apply {
    text = s
    textSize = size
    typeface = context.font(bold)
    setTextColor(context.getColor(color))
}

fun LinearLayout.heading(s: String, top: Int = 0) = text(s, 21f, bold = true, top = top)

/** A sheet of paper on the desk. */
fun LinearLayout.sheet(background: Int = R.drawable.paper, top: Int = 8, content: LinearLayout.() -> Unit) = column(context).also {
    it.setBackgroundResource(background)
    it.setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
    addView(it, gap(context, top))
    it.content()
}

/** Things next to each other; children bring their own weights. */
fun LinearLayout.row(top: Int = 0, content: LinearLayout.() -> Unit) = LinearLayout(context).also {
    it.gravity = Gravity.CENTER_VERTICAL
    it.open()
    addView(it, gap(context, top))
    it.content()
}

/** Line "label … value" with a fine line below; returns the value. */
fun LinearLayout.pair(label: String, value: String, color: Int = R.color.ink, last: Boolean = false, labelColor: Int = R.color.muted, onClick: (() -> Unit)? = null): TextView {
    val right = label(context, value, 13f, color)
    row {
        minimumHeight = context.dp(if (onClick != null) 40 else 30)
        addView(label(context, label, 13f, labelColor, bold = onClick != null), LinearLayout.LayoutParams(0, -2, 1f))
        addView(right)
        if (onClick != null) { isClickable = true; setOnClickListener { onClick() } }
    }
    if (!last) addView(View(context).apply { setBackgroundColor(context.getColor(R.color.line)) }, LinearLayout.LayoutParams(-1, 1))
    return right
}

/** How far something is. */
fun bar(context: Context, color: Int) = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
    progressTintList = ColorStateList.valueOf(context.getColor(color))
    progressBackgroundTintList = ColorStateList.valueOf(context.getColor(R.color.ink))
}

/** Something went wrong: what ([first]) and what helps. */
fun LinearLayout.problem(title: String, first: String, vararg more: String) {
    heading(title)
    sheet(R.drawable.paper_warn) {
        text("▲ $first", bold = true)
        for (line in more) text(line, top = 6)
    }
}

/** "BEISPIELDATEN", so nobody takes a sample for their own EKG. */
fun stamp(context: Context) = label(context, "BEISPIELDATEN", 10f, R.color.warn, bold = true).apply {
    setBackgroundResource(R.drawable.stamp)
    setPadding(context.dp(5), context.dp(3), context.dp(5), context.dp(3))
    letterSpacing = 0.05f
    rotation = -3f
}

enum class Key(val background: Int, val color: Int) {
    MAIN(R.drawable.key, R.color.on_key),
    SECOND(R.drawable.key_second, R.color.ink),
    MARKER(R.drawable.key_marker, R.color.on_pen),
    ALERT(R.drawable.key_alert, R.color.on_rec),
}

fun key(context: Context, label: String, kind: Key = Key.MAIN, onClick: () -> Unit) = label(context, label, 15f, kind.color, bold = true).apply {
    gravity = Gravity.CENTER
    setBackgroundResource(kind.background)
    minHeight = context.dp(44)
    setPadding(context.dp(8), context.dp(6), context.dp(8), context.dp(6))
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
}

fun LinearLayout.key(label: String, kind: Key = Key.MAIN, top: Int = 8, onClick: () -> Unit) =
    key(context, label, kind, onClick).also { addView(it, gap(context, top)) }

/** Two keys side by side. */
fun LinearLayout.keys(left: View, right: View, leftWeight: Float = 1f, top: Int = 8) = row(top) {
    addView(left, LinearLayout.LayoutParams(0, -2, leftWeight).apply { marginEnd = context.dp(6) })
    addView(right, LinearLayout.LayoutParams(0, -2, 1f))
}

@SuppressLint("UseSwitchCompatOrMaterialCode")
fun LinearLayout.toggle(label: String, on: Boolean, change: (Boolean) -> Unit) = Switch(context).also {
    it.text = label
    it.textSize = 14f
    it.typeface = context.font(true)
    it.setTextColor(context.getColor(R.color.ink))
    it.minHeight = context.dp(40)
    it.isChecked = on
    it.setOnCheckedChangeListener { _, v -> change(v) }
    addView(it, LinearLayout.LayoutParams(-1, -2))
}

/** One box of paper per scale and theme, drawn once and repeated from then on. */
private val tiles = HashMap<Triple<Int, Int, Boolean>, Bitmap>()

private fun Context.tile(scale: Scale): Bitmap {
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    return tiles.getOrPut(Triple(scale.pxPerSec, scale.pxPerMv, night)) {
        val w = scale.pxPerSec
        val h = scale.pxPerMv / 2
        val p = Paint()
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            c.drawColor(getColor(R.color.paper))
            p.color = getColor(R.color.grid_minor)
            for (i in 1..4) { c.drawLine(i * w / 5f, 0f, i * w / 5f, h.toFloat(), p); c.drawLine(0f, i * h / 5f, w.toFloat(), i * h / 5f, p) }
            p.color = getColor(R.color.grid_major)
            c.drawRect(0f, 0f, 2f, h.toFloat(), p)
            c.drawRect(0f, 0f, w.toFloat(), 2f, p)
        }
    }
}

/** A piece of EKG on its paper. Only draws when it gets something new. */
class StripView(context: Context, private val scale: Scale = Scale.PAGE, private val small: Boolean = false) : View(context) {
    private val paint = StripPaint(resources.displayMetrics.density).apply {
        ink.color = context.getColor(R.color.ink)
        blank.color = context.getColor(R.color.paper)
        dashes.color = context.getColor(R.color.muted)
        note.color = context.getColor(R.color.muted)
        pen.color = context.getColor(R.color.pen)
        number.color = context.getColor(R.color.pen)
        if (small) ink.strokeWidth *= 0.75f
    }
    private val writer = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.rec) }
    private val paper = Paint().apply { shader = BitmapShader(context.tile(scale), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    private val shift = Matrix()
    private var strip: Strip? = null
    private var from = 0

    /** Red pen at the end of the line: this is live. */
    var live = false
    /** Values that fit; with the pen a little less. */
    val count: Int get() = maxOf(0, width - if (live) penLength else 0) * RATE / scale.pxPerSec
    private val penLength = context.dp(16)

    /** [from] is the place in the recording, so the paper moves along with the line. */
    fun show(s: Strip?, from: Int = 0) {
        strip = s
        this.from = from
        invalidate()
    }

    /** What one small box means right now. */
    fun scaleLabel(): String = strip?.let { Placed(it, scale, maxOf(height, 1)).scale.label } ?: scale.label

    override fun onDraw(canvas: Canvas) {
        canvas.clipRect(0, 0, width, height) // the page around it does not cut anything off
        shift.setTranslate(-(from.toLong() * scale.pxPerSec % (RATE * scale.pxPerSec) / RATE.toFloat()), 0f)
        paper.shader.setLocalMatrix(shift)
        canvas.drawPaint(paper)
        val s = strip ?: return
        val placed = Placed(s, scale, height)
        val gaps = paint.gaps(placed)
        paint.blank(canvas, placed, gaps)
        paint.trace(canvas, placed)
        paint.gapNotes(canvas, placed, gaps)
        paint.marks(canvas, placed, numbers = !small)
        val last = s.samples.lastOrNull()
        if (live && last != null && last != JournalContents.MISSING) {
            val x = placed.x(s.samples.size)
            val y = placed.y(last).coerceIn(0f, height.toFloat())
            val d = resources.displayMetrics.density
            canvas.drawPath(Path().apply {
                moveTo(x, y); lineTo(x + 6 * d, y - 3 * d); lineTo(x + 16 * d, y - 3 * d)
                lineTo(x + 16 * d, y + 3 * d); lineTo(x + 6 * d, y + 3 * d); close()
            }, writer)
        }
    }
}

/** The whole recording in one line; the frame shows which piece is above. Tap or drag to get there. */
class Overview(context: Context, private val contents: JournalContents, private val go: (Int) -> Unit) : View(context) {
    private var picture: Bitmap? = null
    private var frame = 0..0
    private val total = maxOf(1, contents.sampleCount)
    private val edge = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * resources.displayMetrics.density; color = context.getColor(R.color.ink) }

    init { setBackgroundResource(R.drawable.paper) }

    fun show(from: Int, count: Int) { frame = from..from + count; invalidate() }

    private fun drawing(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        val e = contents.envelope(width)
        // spikes from moving must not flatten the rest: leave out the outermost two percent
        val real = e.filter { it != JournalContents.MISSING }.sorted()
        if (real.isEmpty()) return@also
        val low = real[real.size / 50].toFloat()
        val high = real[real.size - 1 - real.size / 50].toFloat()
        fun y(v: Short) = (height * (0.88f - 0.76f * (v - low) / maxOf(high - low, 1f))).coerceIn(2f, height - 2f)
        val p = Paint().apply { color = context.getColor(R.color.muted) }
        for (x in 0 until width) if (e[2 * x] != JournalContents.MISSING) c.drawLine(x.toFloat(), y(e[2 * x]) + 1, x.toFloat(), y(e[2 * x + 1]), p)
        p.color = context.getColor(R.color.pen)
        p.strokeWidth = 1.5f * resources.displayMetrics.density
        for (m in contents.markers) { val x = contents.place(m).toLong() * width / total.toFloat(); c.drawLine(x, 2f, x, height - 2f, p) }
    }

    override fun onDraw(canvas: Canvas) {
        val p = picture?.takeIf { it.width == width && it.height == height } ?: drawing().also { picture = it }
        canvas.drawBitmap(p, 0f, 0f, null)
        val s = edge.strokeWidth / 2
        val least = 4 * resources.displayMetrics.density // six seconds of a long ride would be thinner than a line
        val a = (frame.first.toLong() * width / total + s).coerceAtMost(width - s - least)
        val b = maxOf(a + least, minOf(frame.last.toLong() * width / total - s, width - s))
        canvas.drawRect(a, s, b, height - s, edge)
    }

    @SuppressLint("ClickableViewAccessibility") // the keys below do the same step by step
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        if (e.action != MotionEvent.ACTION_CANCEL) go((e.x / width * total).toInt() - (frame.last - frame.first) / 2)
        return true
    }
}

/** Pull the strip sideways like paper; up and down still scrolls the page. */
@SuppressLint("ClickableViewAccessibility") // the keys below do the same step by step
fun StripView.onPull(scale: Scale = Scale.PAGE, by: (Int) -> Unit) {
    var x = 0f
    var y = 0f
    var pulling = false
    setOnTouchListener { _, e ->
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { x = e.x; y = e.y; pulling = false }
            MotionEvent.ACTION_MOVE -> {
                if (!pulling && abs(e.x - x) > context.dp(6) && abs(e.x - x) > abs(e.y - y)) {
                    pulling = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                val values = ((x - e.x) * RATE / scale.pxPerSec).toInt()
                // what is less than a value stays with the finger for the next time
                if (pulling && values != 0) { by(values); x -= values * scale.pxPerSec / RATE.toFloat() }
            }
        }
        true
    }
}

/** A recording in the list: a strip torn off on the right. */
@SuppressLint("ViewConstructor")
class TornStrip(context: Context) : LinearLayout(context) {
    private val edge = Path()
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.paper) }

    init { orientation = VERTICAL; open(); setWillNotDraw(false); isClickable = true }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        val tooth = context.dp(4).toFloat()
        val n = maxOf(2, (h / tooth / 1.5f).toInt())
        edge.rewind()
        edge.moveTo(0f, 0f)
        for (i in 0..n) edge.lineTo(w - if (i % 2 == 0) tooth else 0f, h * i / n.toFloat())
        edge.lineTo(0f, h.toFloat())
        edge.close()
    }

    override fun draw(canvas: Canvas) {
        canvas.clipPath(edge)
        canvas.drawPath(edge, paper)
        super.draw(canvas)
    }
}
