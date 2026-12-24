package ekg.transfer

import java.net.Inet4Address
import java.nio.ByteBuffer
import java.util.Base64

/**
 * What the phone reads from the screen of the Karoo: where it is, how to recognise it, and a code that works once.
 *
 * Text: `EKG1:` and base64url (no padding) of 59 bytes, big endian:
 *   kind u8 | IPv4 address 4 | port u16 | valid until (epoch s) u32 | one-time code 16 | SHA-256 of the certificate 32
 * 84 characters are the most a QR code of 37 x 37 modules holds with 15 % error correction.
 * The time is only there so that the phone can say "expired"; the Karoo decides by its own clock.
 */
class QrCode(
    val kind: Kind,
    val address: Inet4Address,
    val port: Int,
    val validUntilEpochSec: Long,
    val code: ByteArray,
    val fingerprint: ByteArray,
) {
    enum class Kind(val code: Int) { ONE_RECORDING(1), PAIRING(2) }

    init { require(code.size == CODE_SIZE && fingerprint.size == 32 && port in 1..65535) }

    fun text(): String {
        val b = ByteBuffer.allocate(SIZE)
        b.put(kind.code.toByte()).put(address.address).putShort(port.toShort()).putInt(validUntilEpochSec.toInt()).put(code).put(fingerprint)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(b.array())
    }

    companion object {
        const val PREFIX = "EKG1:"
        const val CODE_SIZE = 16
        const val SIZE = 1 + 4 + 2 + 4 + CODE_SIZE + 32
    }
}
