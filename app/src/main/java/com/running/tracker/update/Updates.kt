package com.running.tracker.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.running.tracker.BuildConfig
import com.running.tracker.log.AppLog
import com.running.tracker.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(
    val version: String,
    val notes: String,
    val pageUrl: String,
    val apkUrl: String?,
)

/** Checks the GitHub repo's latest release and installs its APK. Public repos only. */
object Updates {

    private const val PREFS = "updates"
    private const val KEY_SKIPPED = "skipped_version"

    private val _available = MutableStateFlow<Release?>(null)
    /** Non-null while an update should be proposed to the user. */
    val available: StateFlow<Release?> = _available.asStateFlow()

    val isConfigured: Boolean get() = BuildConfig.GITHUB_REPO.contains('/')

    /**
     * Looks for a newer release. Automatic checks are silent and respect "Skip this version";
     * manual checks always report the result.
     */
    suspend fun check(context: Context, manual: Boolean) {
        if (BuildConfig.DEBUG) {
            // Dev builds are a separate app; new ones come from the "Development build" pre-release.
            if (manual) toast(context, "Dev builds don't update themselves. Install the latest Development build from GitHub.")
            return
        }
        if (!isConfigured) {
            if (manual) toast(context, "Update checks are only active in builds made on GitHub")
            return
        }
        if (!manual && !Settings.current.autoUpdateCheck) return
        val latest: Release? = withContext(Dispatchers.IO) {
            runCatching { fetchLatest() }
                .onFailure { AppLog.w("Update", "Update check failed: ${it.message}") }
                .getOrNull()
        }
        if (latest == null) {
            if (manual) toast(context, "Couldn't reach GitHub. Try again later.")
            return
        }
        AppLog.i("Update", "Latest release ${latest.version}, installed ${BuildConfig.VERSION_NAME}")
        if (!isNewer(latest.version, BuildConfig.VERSION_NAME)) {
            if (manual) toast(context, "You're up to date (v${BuildConfig.VERSION_NAME})")
            return
        }
        if (!manual && latest.version == skippedVersion(context)) return
        _available.value = latest
    }

    fun dismiss() {
        _available.value = null
    }

    fun skip(context: Context, release: Release) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SKIPPED, release.version).apply()
        dismiss()
    }

    private fun skippedVersion(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SKIPPED, null)

    private fun fetchLatest(): Release? {
        val url = URL("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "Running-Android")
        try {
            if (conn.responseCode != 200) {
                AppLog.w("Update", "GitHub answered HTTP ${conn.responseCode} for ${BuildConfig.GITHUB_REPO}")
                return null
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name").endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
            }
            return Release(
                version = json.getString("tag_name").removePrefix("v"),
                notes = json.optString("body").trim(),
                pageUrl = json.optString("html_url"),
                apkUrl = apkUrl,
            )
        } finally {
            conn.disconnect()
        }
    }

    /** Compares "1.10.2" style versions numerically. Suffixes like "-beta" are ignored. */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.removePrefix("v").substringBefore('-').split('.')
            .map { it.toIntOrNull() ?: 0 }
        val r = parts(remote)
        val l = parts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Downloads the release APK into the app cache. [onProgress] gets 0..1, or -1 if size unknown. */
    suspend fun download(context: Context, release: Release, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // drop older downloads
            val target = File(dir, "running-${release.version}.apk")
            val conn = URL(requireNotNull(release.apkUrl)).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Running-Android")
            try {
                check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
                val total = conn.contentLengthLong
                var done = 0L
                conn.inputStream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            done += n
                            onProgress(if (total > 0) done.toFloat() / total else -1f)
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            target
        }

    /**
     * Opens Android's installer for [apk]. Returns false if the user must first allow
     * Running to install apps; in that case the matching settings screen is opened.
     */
    fun install(context: Context, apk: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }

    fun openReleasePage(context: Context, release: Release) {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(release.pageUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun toast(context: Context, text: String) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
}
