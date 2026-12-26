package de.ekgkaroo

import io.hammerhead.karooext.models.KarooEffect

interface KarooLink {
    fun connect(onChange: (Boolean) -> Unit)
    fun dispatch(effect: KarooEffect): Boolean
}

class BluetoothClaim(private val link: KarooLink, private val now: () -> Long) {
    val switchingOn: Boolean get() = false
    fun need(needed: Boolean) {}
    fun lost() {}
    fun stillOff() {}
}
