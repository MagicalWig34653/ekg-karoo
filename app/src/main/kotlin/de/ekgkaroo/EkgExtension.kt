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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Die Karoo-Erweiterung: Fahrtzustand, Rundentaste, Controller-Taste und Datenfeld „EKG“. */
class EkgExtension : KarooExtension("ekg", "0.1") {
    private val app get() = application as App
    private lateinit var karoo: KarooSystemService
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private var noticed = 0

    override val types: List<DataTypeImpl> by lazy { listOf(EkgDataType(app, extension)) }

    override fun onCreate() {
        super.onCreate()
        karoo = KarooSystemService(this)
        karoo.connect { connected -> Log.i(TAG, "Karoo System verbunden: $connected") }
        karoo.addConsumer { state: RideState ->
            app.engine.rideState(when (state) {
                is RideState.Idle -> Ride.IDLE
                is RideState.Recording -> Ride.RECORDING
                is RideState.Paused -> if (state.auto) Ride.PAUSED_AUTO else Ride.PAUSED_MANUAL
            })
        }
        karoo.addConsumer { lap: Lap ->
            Log.i(TAG, "Runde ${lap.number}, Auslöser ${lap.trigger}")
            if (isManualLap(lap.trigger)) app.engine.marker(MarkerSource.LAP_BUTTON)
        }
        timer.scheduleWithFixedDelay(::alertContact, 1, 1, TimeUnit.SECONDS)
    }

    /** Bei schlechtem Kontakt einmal je Aufzeichnung melden; die Meldung verschwindet nach 8 s. */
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
        timer.shutdown()
        karoo.disconnect()
        super.onDestroy()
    }

    private companion object { const val TAG = "EKG" }
}

class EkgDataType(private val app: App, extension: String) : DataTypeImpl(extension, "ekg") {
    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        val timer = Executors.newSingleThreadScheduledExecutor()
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        // Raster hat 60 Zeilen: ab halber Höhe die große Fassung
        val big = config.gridSize.second >= 30
        timer.scheduleWithFixedDelay({
            val f = if (config.preview) app.engine.field().copy(actions = emptyList()) else app.engine.field()
            emitter.updateView(FieldView.render(context, f, big, app.demo))
        }, 0, 1, TimeUnit.SECONDS)
        emitter.setCancellable { timer.shutdownNow() }
    }
}
