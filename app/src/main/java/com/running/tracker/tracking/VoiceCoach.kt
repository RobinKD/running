package com.running.tracker.tracking

import android.content.Context
import android.speech.tts.TextToSpeech
import com.running.tracker.log.AppLog
import com.running.tracker.settings.Settings
import com.running.tracker.settings.Units
import com.running.tracker.settings.VoiceInterval
import com.running.tracker.ui.Fmt
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

/** Speaks distance, time and pace at the interval chosen in settings. */
class VoiceCoach(context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    private var lastDistanceMark = 0
    private var lastTimeMark = 0
    private var lastAnnouncedDistance = 0.0
    private var lastAnnouncedTime = 0L

    override fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            AppLog.w("Voice", "Text-to-speech is not available on this phone")
            return
        }
        val result = engine.setLanguage(Locale.getDefault())
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.ENGLISH)
        }
        ready = true
    }

    /** Called about once per second by the service. */
    fun onTick(s: TrackingSession.State) {
        val interval = Settings.current.voice
        if (interval == VoiceInterval.OFF || s.status != TrackingSession.Status.RECORDING) return
        val elapsed = s.elapsedMs()

        val due = if (interval.distanceUnits > 0) {
            val step = interval.distanceUnits * Fmt.bigUnitM
            val mark = floor(s.distanceM / step).toInt()
            (mark > lastDistanceMark).also { if (it) lastDistanceMark = mark }
        } else {
            val mark = (elapsed / (interval.minutes * 60_000L)).toInt()
            (mark > lastTimeMark).also { if (it) lastTimeMark = mark }
        }
        if (!due) return

        speak(buildText(s, elapsed))
        lastAnnouncedDistance = s.distanceM
        lastAnnouncedTime = elapsed
    }

    private fun buildText(s: TrackingSession.State, elapsed: Long): String {
        val imperial = Settings.current.units == Units.IMPERIAL
        val unitWord = if (imperial) "miles" else "kilometres"
        val distance = s.distanceM / Fmt.bigUnitM
        val parts = mutableListOf(
            "Distance ${"%.2f".format(Locale.US, distance)} $unitWord",
            "time ${spokenDuration(elapsed)}",
        )
        if (Fmt.usesPace(s.type)) {
            Fmt.paceSec(s.distanceM, elapsed)?.let { parts += "average pace ${spokenPace(it)} per ${if (imperial) "mile" else "kilometre"}" }
            val lastD = s.distanceM - lastAnnouncedDistance
            val lastT = elapsed - lastAnnouncedTime
            Fmt.paceSec(lastD, lastT)?.let { parts += "last split ${spokenPace(it)}" }
        } else {
            val speed = Fmt.speedValue(if (elapsed > 0) s.distanceM / (elapsed / 1000.0) else 0.0)
            parts += "average speed ${"%.1f".format(Locale.US, speed)} ${if (imperial) "miles per hour" else "kilometres per hour"}"
        }
        return parts.joinToString(", ") + "."
    }

    private fun spokenDuration(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val sec = total % 60
        return buildList {
            if (h > 0) add("$h hour${if (h > 1) "s" else ""}")
            if (m > 0) add("$m minute${if (m > 1) "s" else ""}")
            if (h == 0L && sec > 0) add("$sec second${if (sec > 1) "s" else ""}")
        }.joinToString(" ").ifEmpty { "0 seconds" }
    }

    private fun spokenPace(secPerUnit: Double): String {
        val total = secPerUnit.roundToInt()
        return "${total / 60} ${if (total / 60 == 1) "minute" else "minutes"} ${total % 60}"
    }

    private fun speak(text: String) {
        val engine = tts
        if (!ready || engine == null) return
        engine.speak(text, TextToSpeech.QUEUE_ADD, null, "running-${System.currentTimeMillis()}")
        AppLog.d("Voice", text)
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
        ready = false
    }
}
