package ekg.transfer

import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer

/** The Wi-Fi the Karoo is in: its own address there and how many bits of it are the network. */
open class LocalNet(val address: Inet4Address, val prefixLength: Int) {
    init { require(prefixLength in 0..32) }

    open operator fun contains(other: InetAddress): Boolean {
        if (other !is Inet4Address) return false
        val mask = if (prefixLength == 0) 0 else -1 shl (32 - prefixLength)
        return bits(other) and mask == bits(address) and mask
    }

    private fun bits(a: Inet4Address) = ByteBuffer.wrap(a.address).int
}
