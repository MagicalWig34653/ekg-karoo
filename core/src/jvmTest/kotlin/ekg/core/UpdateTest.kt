package ekg.core

import kotlin.test.*

/** manifest.json, wie sie der Karoo erwartet (karoo-ext ab 1.1.1). */
class UpdateTest {
    private val json = """{"label":"EKG","packageName":"de.ekgkaroo","latestApkUrl":"https://x.invalid/ekg.apk",
        "latestVersion":"0.3","latestVersionCode":3,"releaseNotes":"Gurt-Akku"}"""

    @Test fun `liest Version und Hinweis`() {
        assertEquals(Release(3, "0.3", "Gurt-Akku"), parseManifest(json, "de.ekgkaroo"))
    }

    @Test fun `fremdes Paket, fehlende Felder und kein JSON werden abgelehnt`() {
        assertFailsWith<IllegalArgumentException> { parseManifest(json, "andere.app") }
        assertFailsWith<IllegalArgumentException> { parseManifest("""{"packageName":"de.ekgkaroo"}""", "de.ekgkaroo") }
        assertFailsWith<IllegalArgumentException> { parseManifest("<html>404</html>", "de.ekgkaroo") }
    }
}
