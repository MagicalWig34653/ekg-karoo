package ekg.core

import kotlin.test.*

/** manifest.json as the Karoo expects it (karoo-ext 1.1.1 and later). */
class UpdateTest {
    private val json = """{"label":"EKG","packageName":"de.ekgkaroo","latestApkUrl":"https://x.invalid/ekg.apk",
        "latestVersion":"0.3","latestVersionCode":3,"releaseNotes":"Gurt-Akku"}"""

    @Test fun `reads version and note`() {
        assertEquals(Release(3, "0.3", "Gurt-Akku"), parseManifest(json, "de.ekgkaroo"))
    }

    @Test fun `a foreign package, missing fields and non-JSON are rejected`() {
        assertFailsWith<IllegalArgumentException> { parseManifest(json, "andere.app") }
        assertFailsWith<IllegalArgumentException> { parseManifest("""{"packageName":"de.ekgkaroo"}""", "de.ekgkaroo") }
        assertFailsWith<IllegalArgumentException> { parseManifest("<html>404</html>", "de.ekgkaroo") }
    }
}
