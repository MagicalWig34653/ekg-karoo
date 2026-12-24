package ekg.transfer

import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** A key with its own certificate, as the Android Keystore makes it on the Karoo. Only on a desktop JVM (keytool). */
fun testIdentity(): ServerIdentity {
    val file = File.createTempFile("identity", ".p12").apply { delete() }
    val password = "changeit" // the file is gone a moment later
    try {
        val p = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "k", "-keyalg", "EC",
            "-groupname", "secp256r1", "-dname", "CN=x", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", password)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { out }
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password.toCharArray()) } }
        return ServerIdentity(store.getKey("k", password.toCharArray()) as PrivateKey, store.getCertificate("k") as X509Certificate)
    } finally { file.delete() }
}
