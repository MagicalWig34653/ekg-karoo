package de.ekgkaroo

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import ekg.core.MarkerSource
import ekg.core.Ride
import ekg.core.isManualLap
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.InRideAlert
import io.hammerhead.karooext.models.Lap
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.ViewConfig
import kotlin.math.abs

/** The Karoo extension: state of the ride, lap button, controller button and the data field "EKG". */
class EkgExtension : KarooExtension("ekg", BuildConfig.VERSION_NAME) {
    private val app get() = application as App
    private lateinit var karoo: KarooSystemService
    private var noticed = 0

    override val types: List<DataTypeImpl> by lazy { listOf(EkgDataType(app, extension)) }

    override fun onCreate() {
        super.onCreate()
        karoo = KarooSystemService(this)
        karoo.connect { connected -> Log.i(TAG, "Karoo system connected: $connected") }
        karoo.addConsumer { state: RideState ->
            app.rideState(when (state) {
                is RideState.Idle -> Ride.IDLE
                is RideState.Recording -> Ride.RECORDING
                is RideState.Paused -> if (state.auto) Ride.PAUSED_AUTO else Ride.PAUSED_MANUAL
            })
        }
        karoo.addConsumer { lap: Lap ->
            Log.i(TAG, "Lap ${lap.number}, trigger ${lap.trigger}")
            if (isManualLap(lap.trigger)) app.engine.marker(MarkerSource.LAP_BUTTON)
        }
        app.onTick = ::alertContact
    }

    /** Bad contact is reported once per recording; the alert goes away after 8 s. */
    private fun alertContact() {
        val n = app.engine.contactNoticeCount
        if (n > noticed) karoo.dispatch(InRideAlert(
            id = "ekg-contact", icon = R.drawable.ic_ekg, title = "EKG: Kontakt schlecht",
            detail = "Gurt anfeuchten, Sitz prüfen. Aufzeichnung läuft.", autoDismissMs = 8_000,
            backgroundColor = R.color.paper, textColor = R.color.ink,
        ))
        noticed = n
    }

    override fun onBonusAction(actionId: String) {
        if (actionId == "marker") app.engine.marker(MarkerSource.CONTROLLER_BUTTON)
    }

    override fun onDestroy() {
        app.onTick = null
        app.removeViewers()
        karoo.disconnect()
        super.onDestroy()
    }

    private companion object { const val TAG = "EKG" }
}

class EkgDataType(private val app: App, extension: String) : DataTypeImpl(extension, "ekg") {
    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        // the grid has 60 rows: from half the height on there is room for the big version
        val big = config.gridSize.second >= 30
        if (config.preview) { // page editor of the Karoo: one still picture
            emitter.updateView(FieldView.render(context, app.engine.field().copy(actions = emptyList()), big, app.demo))
            return
        }
        val viewer = FieldViewer(app, context, big, config.viewSize, emitter::updateView)
        app.addViewer(viewer)
        emitter.setCancellable { app.removeViewer(viewer) }
    }
}

/**
 * Keeps one data field up to date with as few drawings as possible: only when something changed. The clocks run by
 * themselves; the curve, if switched on, is a new picture every 5 s.
 */
class FieldViewer(
    private val app: App,
    private val context: Context,
    private val big: Boolean,
    private val size: Pair<Int, Int>,
    private val send: (RemoteViews) -> Unit,
) : () -> Unit {
    private var shown: Any? = null
    private var sentAt = 0L
    private var curveAt = 0L
    private var startedAt = 0L

    override fun invoke() {
        val now = SystemClock.elapsedRealtime()
        // karoo-ext drops views that follow within 0.9 s; the next tick brings them
        if (now - sentAt < 950) return
        val f = app.engine.field()
        val curve = big && app.prefs.curveInField && f.storageWarning == null && FieldView.hasCurve(f)
        val start = f.elapsedMs?.let { now - it } ?: f.resumeMs?.let { now + it } ?: 0
        val state = listOf(f.withoutClocks(), app.demo, curve, (f.elapsedMs ?: 0) >= 3_600_000)
        val changed = state != shown || abs(start - startedAt) > 1500
        // once a minute in any case, should a drawing ever have got lost
        if (!changed && !(curve && now - curveAt >= CURVE_MS) && now - sentAt < 60_000) return
        val strip = if (curve) strip() else null
        send(FieldView.render(context, f, big, app.demo, strip))
        shown = state
        startedAt = start
        sentAt = now
        if (curve) curveAt = now
    }

    private fun strip(): FieldStrip {
        val density = context.resources.displayMetrics.density
        // what the head and the keys leave over
        val height = (size.second - (94 * density).toInt()).coerceIn(60, size.second)
        return FieldStrip(app.engine.recentStrip(size.first * RATE / Scale.FIELD.pxPerSec), size.first, height, density)
    }

    private companion object { const val CURVE_MS = 5000L }
}
