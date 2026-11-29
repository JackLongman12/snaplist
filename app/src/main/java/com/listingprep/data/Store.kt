package com.listingprep.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saves items as a small JSON file and settings in SharedPreferences. */
class Store(context: Context) {
    private val file = File(context.filesDir, "items.json")
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun loadItems(): List<Item> = runCatching {
        if (!file.exists()) return emptyList()
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { arr.getJSONObject(it).toItem() }
    }.getOrDefault(emptyList())

    fun saveItems(items: List<Item>) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        val tmp = File(file.parentFile, "items.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }

    fun loadSettings() = Settings(
        footer = prefs.getString("footer", null) ?: Settings().footer,
        writingStyle = prefs.getString("writingStyle", null) ?: "",
        autoUpdate = prefs.getBoolean("autoUpdate", true),
        crashReports = prefs.getBoolean("crashReports", true),
        cloudWriting = prefs.getBoolean("cloudWriting2", false),
        region = prefs.getString("region", null) ?: "",
        // Older builds had a city plus a picked state/province; they become one typed area.
        area = prefs.getString("place", null)
            ?: listOf(prefs.getString("city", null).orEmpty(), prefs.getString("areaName", null).orEmpty().substringAfterLast(", "))
                .filter { it.isNotBlank() }.distinct().joinToString(", "),
    )

    fun saveSettings(s: Settings) {
        prefs.edit()
            .putString("footer", s.footer)
            .putString("writingStyle", s.writingStyle)
            .putBoolean("autoUpdate", s.autoUpdate)
            .putBoolean("crashReports", s.crashReports)
            .putBoolean("cloudWriting2", s.cloudWriting)
            .putString("region", s.region)
            .putString("place", s.area)
            .apply()
    }

    /** Anthropic API key for cloud writing with Claude, encrypted with a Keystore key (see [TokenVault]). */
    var claudeKey: String?
        get() = prefs.getString("claudeKeyEnc", null)?.let(TokenVault::decrypt)
        set(v) {
            prefs.edit().apply {
                if (v.isNullOrBlank()) remove("claudeKeyEnc") else putString("claudeKeyEnc", TokenVault.encrypt(v.trim()))
            }.apply()
        }

    /** The price search was removed; deletes the Google AI key older builds saved for it. */
    fun clearOldGeminiKey() {
        prefs.edit().apply { remove("geminiKeyEnc"); remove("ebayIdEnc"); remove("ebaySecretEnc") }.apply()
    }

    /** Deletes settings and keys older builds saved for features that are gone. */
    fun clearOldSettings() {
        prefs.edit().apply {
            listOf("github", "openrouter", "groq", "mistral").forEach { remove("key_$it") }
            listOf(
                "cloudWriting", "writingProvider", "writingModel", "listingInBrowser", "hfTokenEnc", "modelDownloadId",
                "defaultCondition", "onlineLookup", "autoWrite", "useNano", "city", "area", "areaName",
            ).forEach { remove(it) }
        }.apply()
    }

    /** Build the user last opened, and the notes of the update being installed, for the "Updated" pop-up. */

    var lastSeenBuild: Long
        get() = prefs.getLong("lastSeenBuild", 0L)
        set(v) { prefs.edit().putLong("lastSeenBuild", v).apply() }

    var pendingNotes: Pair<Int, String>?
        get() = prefs.getInt("pendingNotesBuild", 0).takeIf { it > 0 }?.let { it to prefs.getString("pendingNotes", "").orEmpty() }
        set(v) { prefs.edit().putInt("pendingNotesBuild", v?.first ?: 0).putString("pendingNotes", v?.second.orEmpty()).apply() }

    /** Newest build seen on GitHub, and the newest one we've already sent a notification about. */
    var availableBuild: Int
        get() = prefs.getInt("availableBuild", 0)
        set(v) { prefs.edit().putInt("availableBuild", v).apply() }


    var lastUpdateCheck: Long
        get() = prefs.getLong("lastUpdateCheck", 0L)
        set(v) { prefs.edit().putLong("lastUpdateCheck", v).apply() }

    private fun Item.toJson() = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("description", description)
        put("price", price)
        put("condition", condition)
        put("notes", notes)
        put("status", status.name)
        put("createdAt", createdAt)
        put("exportedUris", JSONArray().apply { exportedUris.forEach { put(it) } })
        put("codes", JSONArray().apply { codes.forEach { put(it) } })
        put("identity", identity)
        put("unsure", unsure)
        put("photos", JSONArray().apply {
            photos.forEach { p ->
                put(JSONObject().apply {
                    put("uri", p.uri)
                    put("takenAt", p.takenAt)
                })
            }
        })
    }

    private fun JSONObject.toItem(): Item {
        val ps = getJSONArray("photos")
        return Item(
            id = getString("id"),
            photos = (0 until ps.length()).map {
                val p = ps.getJSONObject(it)
                Photo(p.getString("uri"), p.optLong("takenAt"))
            },
            title = optString("title"),
            description = optString("description"),
            price = optString("price"),
            condition = optString("condition", "Good"),
            notes = optString("notes"),
            status = runCatching { Status.valueOf(optString("status")) }.getOrDefault(Status.DRAFT),
            createdAt = optLong("createdAt"),
            exportedUris = optJSONArray("exportedUris")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
            identity = optString("identity"),
            unsure = optBoolean("unsure", false),
            codes = optJSONArray("codes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        )
    }
}
