package ekg.transfer

import java.security.MessageDigest
import java.security.SecureRandom

/** Why a phone is turned away; [wire] is what it gets to read. */
enum class Refusal(val wire: String) { DENIED("denied"), EXPIRED("expired"), USED("used") }

/**
 * Who may come in and what they get to see. A phone is its public key. The first phone that shows the one-time [code] in
 * time owns this access; every other one is turned away, also with the right code.
 * [clock] must not jump (time since boot).
 */
class Access private constructor(
    kind: QrCode.Kind?,
    /** The only recording to be seen; null = all finished ones. */
    val onlyId: String?,
    code: ByteArray?,
    private var owner: ByteArray?,
    private val validMs: Long,
    private val clock: () -> Long,
) {
    companion object {
        const val VALID_MS = 5 * 60_000L

        private fun newCode() = ByteArray(QrCode.CODE_SIZE).also { SecureRandom().nextBytes(it) }

        /** For one QR code: this recording, this phone, at most [validMs]. */
        fun oneRecording(id: String, clock: () -> Long, validMs: Long = VALID_MS) =
            Access(QrCode.Kind.ONE_RECORDING, id, newCode(), null, validMs, clock)

        /** For the QR code that pairs: the time limit ends with the pairing. */
        fun pairing(clock: () -> Long, validMs: Long = VALID_MS) =
            Access(QrCode.Kind.PAIRING, null, newCode(), null, validMs, clock)

        /** For a phone that was paired before. */
        fun paired(phoneKey: ByteArray) = Access(null, null, null, phoneKey, 0, { 0 })
    }

    /** What kind of QR code this is, null = none: a paired phone. */
    @Volatile var kind = kind
        private set
    var code = code
        private set
    private val from = clock()

    /** The pairing code has done its work: from now on this is the access of the paired phone, on the same server. */
    @Synchronized fun settle() {
        check(kind == QrCode.Kind.PAIRING && owner != null)
        kind = null
        code = null
    }

    /** Time left, null = without limit. */
    @Synchronized fun remainingMs(): Long? =
        if (code == null || kind == QrCode.Kind.PAIRING && owner != null) null else maxOf(0, validMs - (clock() - from))

    /** Null = come in. A wrong code only ever hears "denied". */
    @Synchronized fun admit(phoneKey: ByteArray, shown: ByteArray?): Refusal? {
        val known = owner?.let { MessageDigest.isEqual(it, phoneKey) } ?: false
        if (!known && (code == null || shown == null || !MessageDigest.isEqual(code, shown))) return Refusal.DENIED
        if (remainingMs() == 0L) return Refusal.EXPIRED
        if (!known && owner != null) return Refusal.USED
        owner = phoneKey
        return null
    }

    fun sees(id: String): Boolean = onlyId == null || onlyId == id
}
