package ekg.core

import org.json.JSONException
import org.json.JSONObject

/** Die Felder der manifest.json, die für „neue Version“ zählen. */
data class Release(val versionCode: Long, val version: String, val notes: String?)

fun parseManifest(json: String, packageName: String): Release = try {
    val o = JSONObject(json)
    require(o.getString("packageName") == packageName) { "manifest.json gehört zu einer anderen App" }
    Release(o.getLong("latestVersionCode"), o.getString("latestVersion"), o.optString("releaseNotes").ifEmpty { null })
} catch (e: JSONException) {
    throw IllegalArgumentException("keine manifest.json", e)
}
