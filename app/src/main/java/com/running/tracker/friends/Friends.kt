package com.running.tracker.friends

import android.content.Context
import com.running.tracker.data.ActivityStore
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class Friend(
    val id: String,
    val name: String,
    val addedAt: Long,
    /** When their data was last received (0 = never). */
    val updatedAt: Long = 0L,
    val activityCount: Int = 0,
)

/**
 * Friends and the activity stats they shared, stored on this phone only.
 *
 * Shared data is a small ZIP ("share package") with `share.json`: who sent it and the
 * stats of the chosen activities (no GPS routes). It travels by any messaging app or
 * directly phone to phone (see [NearbyShare]).
 */
object Friends {
    private const val FORMAT = "running-share"
    private const val ENTRY = "share.json"

    private lateinit var dir: File
    private lateinit var store: ActivityStore
    private val _friends = MutableStateFlow<List<Friend>>(emptyList())
    val friends: StateFlow<List<Friend>> = _friends.asStateFlow()

    fun init(context: Context) {
        dir = File(context.filesDir, "friends").apply { mkdirs() }
        store = ActivityStore(context)
        _friends.value = load()
    }

    // ---------------------------------------------------------------- friends list

    @Synchronized
    fun add(id: String, name: String): Friend {
        require(id != Profile.id) { "That's your own code" }
        val list = _friends.value.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val friend = if (i >= 0) list[i].copy(name = name) else Friend(id, name, System.currentTimeMillis())
        if (i >= 0) list[i] = friend else list += friend
        save(list)
        if (i < 0) AppLog.i("Friends", "Added friend $name")
        return friend
    }

    @Synchronized
    fun remove(id: String) {
        save(_friends.value.filterNot { it.id == id })
        File(dir, "$id.json").delete()
        AppLog.i("Friends", "Removed a friend")
    }

    fun get(id: String): Friend? = _friends.value.firstOrNull { it.id == id }

    /** The activities a friend shared with you. */
    fun activities(id: String): List<ActivitySummary> = runCatching {
        val arr = JSONArray(File(dir, "$id.json").readText())
        List(arr.length()) { store.summaryFromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    // ---------------------------------------------------------------- packages

    /** Writes a share package with the stats of [activities]. Returns the file (in the cache). */
    fun buildPackage(context: Context, activities: List<ActivitySummary>): File {
        val json = JSONObject()
            .put("format", FORMAT)
            .put("version", 1)
            .put("sender", JSONObject().put("id", Profile.id).put("name", Profile.name.value))
            .put("createdAt", System.currentTimeMillis())
            .put("activities", JSONArray().apply { activities.forEach { put(store.summaryToJson(it)) } })
        val outDir = File(context.cacheDir, "share").apply { mkdirs() }
        outDir.listFiles()?.forEach { it.delete() }
        val safeName = Profile.name.value.ifEmpty { "friend" }.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').lowercase()
        val file = File(outDir, "running-$safeName-${LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)}.zip")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(ENTRY))
            zip.write(json.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        AppLog.i("Friends", "Built a share package with ${activities.size} activities")
        return file
    }

    /** True if [bytes] is a share package (as opposed to a GPX/TCX ZIP). */
    fun isPackage(bytes: ByteArray): Boolean = readEntry(bytes) != null

    class Received(val friend: Friend, val newActivities: Int, val total: Int)

    /** Stores a received package; the sender becomes (or stays) a friend. */
    @Synchronized
    fun importPackage(bytes: ByteArray): Received {
        val text = readEntry(bytes) ?: throw IllegalArgumentException("not a Running share package")
        val o = JSONObject(text)
        require(o.optString("format") == FORMAT) { "not a Running share package" }
        val sender = o.getJSONObject("sender")
        val id = sender.getString("id")
        require(id != Profile.id) { "this is your own share package" }
        val name = sender.optString("name").ifEmpty { "Friend" }
        add(id, name)

        val incoming = o.getJSONArray("activities").let { arr -> List(arr.length()) { store.summaryFromJson(arr.getJSONObject(it)) } }
        val merged = activities(id).associateBy { it.id }.toMutableMap()
        val before = merged.size
        incoming.forEach { merged[it.id] = it }
        val all = merged.values.sortedByDescending { it.startTime }
        File(dir, "$id.json").writeText(JSONArray().apply { all.forEach { put(store.summaryToJson(it)) } }.toString())

        val list = _friends.value.map { f ->
            if (f.id == id) f.copy(updatedAt = System.currentTimeMillis(), activityCount = all.size) else f
        }
        save(list)
        AppLog.i("Friends", "Received ${incoming.size} activities from $name (${all.size - before} new)")
        return Received(list.first { it.id == id }, all.size - before, all.size)
    }

    private fun readEntry(bytes: ByteArray): String? = runCatching {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var result: String? = null
            while (result == null) {
                val e = zip.nextEntry ?: break
                if (e.name == ENTRY) result = zip.readBytes().toString(Charsets.UTF_8)
            }
            result
        }
    }.getOrNull()

    // ---------------------------------------------------------------- storage

    private fun load(): List<Friend> = runCatching {
        val arr = JSONArray(File(dir, "friends.json").readText())
        List(arr.length()) {
            val o = arr.getJSONObject(it)
            Friend(o.getString("id"), o.getString("name"), o.getLong("addedAt"), o.optLong("updatedAt"), o.optInt("activityCount"))
        }
    }.getOrDefault(emptyList())

    private fun save(list: List<Friend>) {
        _friends.value = list
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("name", it.name).put("addedAt", it.addedAt)
                    .put("updatedAt", it.updatedAt).put("activityCount", it.activityCount),
            )
        }
        File(dir, "friends.json").writeText(arr.toString())
    }
}
