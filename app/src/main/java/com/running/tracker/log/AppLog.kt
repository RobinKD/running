package com.running.tracker.log

import android.content.Context
import android.os.Build
import android.util.Log
import com.running.tracker.BuildConfig
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * Small on-device log. Lines go to Logcat and to `files/logs/running.log`.
 * When the file passes ~512 KB it becomes `running.1.log` and a new one starts,
 * so at most ~1 MB is kept.
 */
object AppLog {

    enum class Level(val letter: Char) { DEBUG('D'), INFO('I'), WARN('W'), ERROR('E') }

    class Entry(val level: Level, val text: String)

    private const val MAX_BYTES = 512 * 1024
    private val writer = Executors.newSingleThreadExecutor()
    private val timeFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
    private val entryStart = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} ([DIWE])/""")

    private var dir: File? = null
    private val current get() = File(dir, "running.log")
    private val previous get() = File(dir, "running.1.log")
    private val crashFile get() = File(dir, "crash.txt")
    private val recordingFlag get() = File(dir, "recording.flag")

    /** True if the previous run ended while a recording was in progress. */
    var recordingWasInterrupted = false
        private set

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
        if (recordingFlag.exists()) {
            recordingWasInterrupted = true
            recordingFlag.delete()
            w("App", "The previous recording was interrupted: the app was closed while recording")
        }
    }

    fun d(tag: String, msg: String) = log(Level.DEBUG, tag, msg, null)
    fun i(tag: String, msg: String) = log(Level.INFO, tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = log(Level.WARN, tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = log(Level.ERROR, tag, msg, t)

    private fun log(level: Level, tag: String, msg: String, t: Throwable?) {
        val priority = when (level) {
            Level.DEBUG -> Log.DEBUG
            Level.INFO -> Log.INFO
            Level.WARN -> Log.WARN
            Level.ERROR -> Log.ERROR
        }
        Log.println(priority, "Running/$tag", if (t == null) msg else "$msg\n${t.stackTraceToString()}")
        if (dir == null) return
        val line = format(level, tag, msg, t)
        writer.execute { appendLine(line) }
    }

    private fun format(level: Level, tag: String, msg: String, t: Throwable?): String = buildString {
        append(LocalDateTime.now().format(timeFormat)).append(' ')
        append(level.letter).append('/').append(tag).append(": ").append(msg)
        if (t != null) append('\n').append(t.stackTraceToString().trimEnd())
    }

    private fun appendLine(line: String) {
        try {
            val file = current
            if (file.length() > MAX_BYTES) {
                previous.delete()
                file.renameTo(previous)
            }
            current.appendText(line + "\n")
        } catch (_: Exception) {
            // Logging must never crash the app.
        }
    }

    // --- Recording marker: lets us tell, after a restart, that Android killed a recording. ---

    fun setRecording(active: Boolean) {
        if (dir == null) return
        writer.execute {
            runCatching { if (active) recordingFlag.writeText("1") else recordingFlag.delete() }
        }
    }

    fun clearInterruptedNotice() {
        recordingWasInterrupted = false
    }

    // --- Crashes ---

    /** Called from the uncaught-exception handler; writes synchronously because the process is dying. */
    fun writeCrash(thread: Thread, t: Throwable) {
        if (dir == null) return
        val text = format(Level.ERROR, "Crash", "Uncaught exception in thread ${thread.name}", t)
        runCatching { crashFile.writeText(text) }
        runCatching { current.appendText(text + "\n") }
    }

    fun lastCrash(): String? = dir?.let { crashFile.takeIf { it.exists() }?.readText() }

    fun clearCrash() {
        dir?.let { crashFile.delete() }
    }

    // --- Reading, clearing, sharing ---

    /** All entries, oldest first. Multi-line entries (stack traces) are kept together. */
    fun readEntries(): List<Entry> {
        if (dir == null) return emptyList()
        val lines = listOf(previous, current).filter { it.exists() }.flatMap { it.readLines() }
        val out = ArrayList<Entry>()
        var level = Level.INFO
        val buffer = StringBuilder()
        fun flush() {
            if (buffer.isNotEmpty()) out += Entry(level, buffer.toString())
            buffer.clear()
        }
        for (line in lines) {
            val match = entryStart.find(line)
            if (match != null) {
                flush()
                level = Level.entries.first { it.letter == match.groupValues[1][0] }
                buffer.append(line)
            } else if (line.isNotEmpty()) {
                if (buffer.isNotEmpty()) buffer.append('\n')
                buffer.append(line)
            }
        }
        flush()
        return out
    }

    fun clear() {
        writer.execute {
            runCatching { current.delete(); previous.delete() }
        }
        i("App", "Log cleared")
    }

    /** Builds a text file with device info and the whole log, ready to share. */
    fun exportFile(context: Context): File {
        val outDir = File(context.cacheDir, "logs-export").apply { mkdirs() }
        outDir.listFiles()?.forEach { it.delete() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val out = File(outDir, "running-log-$stamp.txt")
        out.bufferedWriter().use { w ->
            w.write("Running ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
            w.write("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            w.write("Exported: ${LocalDateTime.now()}\n\n")
            listOf(previous, current).filter { it.exists() }.forEach { w.write(it.readText()) }
        }
        return out
    }
}
