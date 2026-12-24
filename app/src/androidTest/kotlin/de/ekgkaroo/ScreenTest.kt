package de.ekgkaroo

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import ekg.core.EcgSimulator
import ekg.core.EkgEngine
import ekg.core.MarkerSource
import ekg.core.Ride
import ekg.core.Settings
import ekg.core.SimulatedStrap
import java.io.File
import kotlin.test.assertTrue

/** What tests need that work the app through its screen. */
abstract class ScreenTest {
    protected val instr = InstrumentationRegistry.getInstrumentation()
    protected val app = instr.targetContext.applicationContext as App
    protected val theme = InstrumentationRegistry.getArguments().getString("theme") ?: "light"
    protected val shots = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }

    protected fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instr.uiAutomation.executeShellCommand(cmd)).use { String(it.readBytes()) }

    protected fun shot(name: String) {
        instr.waitForIdleSync()
        Thread.sleep(700)
        val bmp = instr.uiAutomation.takeScreenshot()
        File(shots, "$name-$theme.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected fun await(what: String, ms: Long = 20_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (check()) return
            Thread.sleep(200)
        }
        shot("failed-${what.filter { it.isLetterOrDigit() }.take(30)}")
        throw AssertionError("not reached: $what")
    }

    protected fun nodes(text: String): List<AccessibilityNodeInfo> =
        instr.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty()
            .filter { it.text?.contains(text) == true } // the search itself ignores upper and lower case

    protected fun see(text: String, ms: Long = 20_000) = await("“$text” on the screen", ms) { nodes(text).isNotEmpty() }

    protected fun tap(text: String) {
        see(text)
        var n: AccessibilityNodeInfo? = nodes(text).last()
        while (n != null && !n.isClickable) n = n.parent
        assertTrue(n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK), "“$text” cannot be tapped")
        instr.waitForIdleSync()
    }

    protected fun swipe(x0: Int, y0: Int, x1: Int, y1: Int) { shell("input swipe $x0 $y0 $x1 $y1 300"); instr.waitForIdleSync() }

    protected fun scrollDown() = swipe(240, 600, 240, 80)

    protected fun start(screen: String): Activity = instr.startActivitySync(
        Intent(app, MainActivity::class.java).putExtra("screen", screen)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
    )

    protected fun finish(a: Activity) = instr.runOnMainSync { a.finish() }

    /** A recording in the past, with a clock set by hand, through the same engine. */
    protected fun record(startMs: Long, seconds: Int, outages: List<LongRange> = emptyList(), markers: Int = 0, end: Boolean = true) {
        var now = startMs
        val e = EkgEngine(app.recordings, { now }, { Settings() }, { SimulatedStrap(EcgSimulator(startMs, bpm = 72), outages) },
            { 1L shl 34 }, { "Beispieldaten" })
        e.rideState(Ride.RECORDING)
        for (s in 1..seconds * 2) {
            now += 500
            e.tick()
            if (markers > 0 && s % (seconds * 2 / (markers + 1)) == 0 && s < seconds * 2 - 2) e.marker(MarkerSource.FIELD_TAP)
        }
        if (end) e.rideState(Ride.IDLE)
    }

    /** Ends what was started by hand, as the end of a ride does. */
    protected fun endRide() { app.rideState(Ride.RECORDING); app.rideState(Ride.IDLE) }
}
