package de.ekgkaroo

import ekg.core.EcgSimulator
import ekg.core.EkgEngine
import ekg.core.H10Radio
import ekg.core.H10Strap
import ekg.core.PolarPmd
import ekg.core.Ride
import ekg.core.Settings
import io.hammerhead.karooext.models.KarooEffect
import io.hammerhead.karooext.models.RequestBluetooth
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How long the replayed Karoo takes to switch Bluetooth on after a request. */
private const val SWITCH_ON_MS = 20_000L

/**
 * Bluetooth goes off in the middle of a ride: the real recording engine and H10 logic, with a radio that behaves like
 * [H10Adapter] (no link while Bluetooth is off, no callback when it drops) and a Karoo that switches it on when asked.
 */
class BluetoothLossTest {
    private var now = 1_797_429_600_000L
    private var radioOn = true
    private var onAt = -1L
    private var linked = false
    private var links = 0
    private var requests = 0

    private val karoo = object : KarooLink {
        override fun connect(onChange: (Boolean) -> Unit) = onChange(true)
        override fun dispatch(effect: KarooEffect): Boolean {
            if (effect is RequestBluetooth) {
                requests++
                if (!radioOn && onAt < 0) onAt = now + SWITCH_ON_MS
            }
            return true
        }
    }

    private lateinit var strap: H10Strap
    private val radio = object : H10Radio {
        override fun open(lowPower: Boolean): Boolean {
            if (!radioOn) return false
            linked = true
            links++
            strap.onLinked(now)
            strap.onStreaming()
            return true
        }
        override fun close() { linked = false }
    }

    @Test fun theRecordingSurvivesBluetoothGoingOff() {
        strap = H10Strap(radio)
        val claim = BluetoothClaim(karoo) { now }
        val engine = EkgEngine(Files.createTempDirectory("ekg").toFile(), { now }, { Settings() }, { strap }, { 1L shl 34 }, { "Polar H10" })
        val heart = EcgSimulator(1, bpm = 72)
        var strapNs = 1_000_000_000_000L
        fun run(seconds: Int) = repeat(seconds * 2) {
            now += 500
            strapNs += 500_000_000
            if (onAt in 0..now) { radioOn = true; onAt = -1; engine.searchAgain() } // App: Bluetooth state changed
            if (!radioOn) claim.stillOff()
            val values = heart.next(65) // the heart beats on, heard or not
            if (radioOn && linked) strap.onData(PolarPmd.frame(values, strapNs), now)
            engine.tick()
        }

        claim.need(true)
        engine.rideState(Ride.RECORDING)
        run(30)
        val id = engine.activeId!!
        val before = engine.recentSamples(5)

        radioOn = false
        linked = false
        claim.lost() // App: Bluetooth state changed to off
        run(15)
        assertEquals(id, engine.activeId, "the recording goes on without the strap")
        run(45)

        assertTrue(radioOn, "Bluetooth was not asked for again")
        assertEquals(2, requests)
        assertEquals(2, links, "the strap is connected again by itself")
        assertEquals(id, engine.activeId)
        assertEquals(1, engine.field().gapCount)
        engine.rideState(Ride.IDLE)
        assertEquals(listOf(id), engine.store.list().map { it.id }, "one recording, nothing started anew")
        val c = engine.store.detail(id).contents!!
        val all = ShortArray(c.sampleCount)
        val heard = BooleanArray(c.sampleCount)
        for (b in c.samples) b.values.forEachIndexed { i, v -> all[b.firstIndex.toInt() + i] = v; heard[b.firstIndex.toInt() + i] = true }
        val missing = heard.count { !it }
        assertTrue(c.sampleCount > 85 * 130, "recorded to the end: ${c.sampleCount}")
        assertTrue(missing in 15 * 130..40 * 130, "the gap shows what was not heard: $missing")
        assertTrue(heard.take(29 * 130).all { it }, "what came before is still there")
        assertContentEquals(before, all.copyOfRange(30 * 130 - before.size, 30 * 130))
    }
}
