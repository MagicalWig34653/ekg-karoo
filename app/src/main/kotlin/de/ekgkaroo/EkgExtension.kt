package de.ekgkaroo

import android.content.Context
import android.util.Log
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
            id = "ekg-kontakt", icon = R.drawable.ic_ekg, title = "EKG: Kontakt schlecht",
            detail = "Gurt anfeuchten, Sitz prüfen. Aufzeichnung läuft.", autoDismissMs = 8_000,
            backgroundColor = R.color.card, textColor = R.color.text,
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
        val update = { emitter.updateView(FieldView.render(context, app.engine.field(), big, app.demo)) }
        app.addViewer(update)
        emitter.setCancellable { app.removeViewer(update) }
    }
}
