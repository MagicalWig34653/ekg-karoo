package ekg.transfer

import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * The key the Karoo identifies itself with, made anew for every QR code. The private key may stay locked in the Android
 * Keystore; the certificate around it says nothing, the phone only compares its [fingerprint].
 */
class ServerIdentity(private val key: PrivateKey, private val certificate: X509Certificate) {
    val fingerprint: ByteArray = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)

    /**
     * The name the Karoo goes by in the Wi-Fi (Bonjour). A paired phone derives the same one; to everybody else it is random,
     * and it says neither "EKG" nor "Karoo".
     */
    val serviceName: String = MessageDigest.getInstance("SHA-256").digest("service".toByteArray() + fingerprint).take(8).joinToString("") { "%02x".format(it) }

    internal fun context(): SSLContext = SSLContext.getInstance("TLS").apply { init(arrayOf(OnlyKey()), null, null) }

    /** The key store can hold other keys, but this server only ever shows this one. */
    private inner class OnlyKey : X509ExtendedKeyManager() {
        private val alias = "karoo"
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = alias
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = key
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    }
}
