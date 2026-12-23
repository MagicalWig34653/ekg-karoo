package ekg.core

import org.json.JSONException
import org.json.JSONObject

/** The fields of manifest.json that count for "new version". */
data class Release(val versionCode: Long, val version: String, val notes: String?)

fun parseManifest(json: String, packageName: String): Release = try {
    val o = JSONObject(json)
    require(o.getString("packageName") == packageName) { "manifest.json belongs to another app" }
    Release(o.getLong("latestVersionCode"), o.getString("latestVersion"), o.optString("releaseNotes").ifEmpty { null })
} catch (e: JSONException) {
    throw IllegalArgumentException("not a manifest.json", e)
}
