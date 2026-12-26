package de.ekgkaroo

import io.hammerhead.karooext.models.KarooEffect
import io.hammerhead.karooext.models.ReleaseBluetooth
import io.hammerhead.karooext.models.RequestBluetooth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Karoo system service without a Karoo: comes and goes when the test says so. */
private class ReplayedKaroo : KarooLink {
    private var up = false
    var connects = 0
        private set
    val sent = mutableListOf<String>()
    private var listener: (Boolean) -> Unit = {}

    override fun connect(onChange: (Boolean) -> Unit) { connects++; listener = onChange; if (up) onChange(true) }

    override fun dispatch(effect: KarooEffect): Boolean {
        if (!up) return false
        sent += when (effect) {
            is RequestBluetooth -> "request ${effect.resourceId}"
            is ReleaseBluetooth -> "release ${effect.resourceId}"
            else -> effect.toString()
        }
        return true
    }

    fun arrive() { up = true; listener(true) }
    fun die() { up = false; listener(false) }
}

private const val ASK = "request ekg"
private const val LET_GO = "release ekg"

class BluetoothClaimTest {
    private var now = 1_000L
    private val karoo = ReplayedKaroo()
    private val claim = BluetoothClaim(karoo) { now }

    @Test fun requestsOnceWhileNeeded() {
        karoo.arrive()
        claim.need(true)
        claim.need(true)
        assertEquals(listOf(ASK), karoo.sent)
        assertEquals(1, karoo.connects)
    }

    @Test fun releasesWhenNothingNeedsItAnyMore() {
        karoo.arrive()
        claim.need(true)
        claim.need(false)
        claim.need(false)
        assertEquals(listOf(ASK, LET_GO), karoo.sent)
    }

    @Test fun neverNeededNeverBindsTheService() {
        claim.need(false)
        assertEquals(0, karoo.connects)
    }

    @Test fun requestsWhenTheServiceComesLater() {
        claim.need(true)
        assertEquals(emptyList(), karoo.sent)
        karoo.arrive()
        assertEquals(listOf(ASK), karoo.sent)
    }

    @Test fun requestsAgainAfterEveryNewConnection() {
        claim.need(true)
        karoo.arrive()
        karoo.die()
        karoo.arrive()
        assertEquals(listOf(ASK, ASK), karoo.sent)
    }

    @Test fun nothingToRequestForAServiceThatComesAfterTheNeed() {
        claim.need(true)
        claim.need(false)
        karoo.arrive()
        assertEquals(emptyList(), karoo.sent)
    }

    @Test fun withoutTheServiceItSaysSwitchingOnOnlyForAWhile() {
        claim.need(true)
        assertTrue(claim.switchingOn)
        now += 8_000
        assertFalse(claim.switchingOn, "no service: Bluetooth stays off and the page has to say so")
        assertEquals(emptyList(), karoo.sent)
    }

    @Test fun bluetoothGoingOffIsAnsweredWithANewRequest() {
        karoo.arrive()
        claim.need(true)
        now += 3_600_000
        claim.lost()
        assertEquals(listOf(ASK, LET_GO, ASK), karoo.sent)
        assertTrue(claim.switchingOn)
    }

    @Test fun bluetoothGoingOffUnneededIsLeftAlone() {
        karoo.arrive()
        claim.lost()
        assertEquals(emptyList(), karoo.sent)
    }

    @Test fun asksAgainNowAndThenWhileItStaysOff() {
        karoo.arrive()
        claim.need(true)
        now += 29_000
        claim.stillOff()
        assertEquals(listOf(ASK), karoo.sent)
        now += 1_000
        claim.stillOff()
        claim.stillOff()
        assertEquals(listOf(ASK, LET_GO, ASK), karoo.sent)
        assertFalse(claim.switchingOn, "the page does not flip back by itself")
    }
}
