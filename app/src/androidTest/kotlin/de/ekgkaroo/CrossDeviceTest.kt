package de.ekgkaroo

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ekg.core.Ride
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals

/**
 * The Karoo's half of a run with the real iPhone app in a simulator; only with `-e cross true`, because tools/cross-e2e.sh of
 * ekg-ios plays the other half: it reads the QR code from the picture, and afterwards nobody touches either app.
 */
@RunWith(AndroidJUnit4::class)
class CrossDeviceTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val app = instr.targetContext.applicationContext as App
    private val theme = args.getString("theme") ?: "light"
    private val shots = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }

    @Before fun clean() {
        assumeTrue(args.getString("cross") == "true")
        app.rideState(Ride.IDLE)
        app.recordings.listFiles()?.forEach { it.delete() }
        app.prefs.noticeAccepted = true
        app.prefs.strapAddress = null
        app.transfer.unpair()
        app.engine.applySettings()
    }

    @After fun leave() { if (args.getString("cross") == "true") { app.transfer.unpair(); app.transfer.testNet = null; app.rideState(Ride.IDLE) } }

    private fun open(page: Class<out Activity>, vararg extras: Pair<String, Any>) = instr.startActivitySync(
        Intent(app, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).apply {
            for ((k, v) in extras) if (v is Boolean) putExtra(k, v) else putExtra(k, v.toString())
        })

    /** Written under another name first: whoever waits for the picture must not read half of it. */
    private fun shot(name: String) {
        instr.waitForIdleSync()
        Thread.sleep(700)
        val part = File(shots, "part")
        part.outputStream().use { instr.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        part.renameTo(File(shots, "$name-$theme.png"))
    }

    private fun await(what: String, seconds: Int, check: () -> Boolean) {
        repeat(seconds * 5) { if (check()) return; Thread.sleep(200) }
        throw AssertionError("not reached: $what")
    }

    private fun ride() {
        app.rideState(Ride.RECORDING)
        Thread.sleep(15_000)
        app.rideState(Ride.IDLE)
        await("the ride is saved", 20) { app.engine.activeId == null && !app.engine.waiting }
    }

    private fun onPhone() = app.engine.store.list().filter(app.transfer::onPhone).size

    @Test fun pairedOnceThenByItself() {
        ride()
        open(TransferHostActivity::class.java, "tunnel" to true)
        await("reachable", 20) { app.transfer.port != null }
        shot("cross-code")
        await("the iPhone paired and has the recording", 280) { app.transfer.pairing != null && onPhone() == 1 }
        shot("cross-paired")
        app.transfer.hideCode() // the page is left
        ride()
        await("the new one came by itself", 60) { onPhone() == 2 }
        open(MainActivity::class.java, "screen" to "list")
        shot("cross-list")
        assertEquals(2, app.engine.store.list().size)
    }
}
