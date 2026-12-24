package ekg.transfer

import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** A key with its own certificate, as the Android Keystore makes it on the Karoo. Only on a desktop JVM (keytool). */
fun testIdentity(): ServerIdentity =
    testKey().run { ServerIdentity(getKey("k", PASSWORD) as PrivateKey, getCertificate("k") as X509Certificate) }

internal val PASSWORD = "changeit".toCharArray() // the file is gone a moment later

internal fun testKey(): KeyStore {
    val file = File.createTempFile("identity", ".p12").apply { delete() }
    try {
        val p = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "k", "-keyalg", "EC",
            "-groupname", "secp256r1", "-dname", "CN=x", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", String(PASSWORD))
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { out }
        return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD) } }
    } finally { file.delete() }
}
