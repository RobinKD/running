package com.running.tracker.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import kotlinx.coroutines.flow.MutableStateFlow
import org.xmlpull.v1.XmlPullParserException

class ImportResult(
    val imported: List<ActivitySummary>,
    val duplicates: Int,
    val failures: List<String>,
)

/** Imports files chosen in the file picker or shared to the app from another app. */
object Importer {

    /** Files shared or opened with Running from another app, waiting to be imported. */
    val pending = MutableStateFlow<List<Uri>>(emptyList())

    /** Blocking: call from a background thread. */
    fun run(context: Context, store: ActivityStore, uris: List<Uri>): ImportResult {
        val imported = ArrayList<ActivitySummary>()
        val failures = ArrayList<String>()
        var duplicates = 0

        for (uri in uris) {
            val name = displayName(context, uri) ?: uri.lastPathSegment ?: "file"
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw ImportException("couldn't open the file")
                input.use { stream ->
                    val tracks = TrackImport.parse(stream, name) { entry, e ->
                        failures += "$entry: ${reason(e)}"
                        AppLog.w("Import", "Skipped $entry: ${reason(e)}")
                    }
                    for (track in tracks) {
                        val saved = store.importTrack(track)
                        if (saved == null) duplicates++ else imported += saved
                    }
                }
            } catch (e: Exception) {
                failures += "$name: ${reason(e)}"
                AppLog.w("Import", "Couldn't import $name: ${reason(e)}", e.takeUnless { it is ImportException })
            }
        }
        AppLog.i(
            "Import",
            "Imported ${imported.size} activit${if (imported.size == 1) "y" else "ies"}, " +
                "$duplicates already present, ${failures.size} failed",
        )
        return ImportResult(imported, duplicates, failures)
    }

    private fun reason(e: Exception): String = when (e) {
        is ImportException -> e.message ?: "invalid file"
        is XmlPullParserException -> "not a valid GPX or TCX file"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()
}
