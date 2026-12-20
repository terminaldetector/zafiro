package com.niki914.zafiro.app.trigger

import android.content.Context
import com.niki914.zafiro.repo.SettingsJsonCodecUtils
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

internal const val MAX_GREETING = 100
internal const val MAX_GAIN_DB = 12

internal data class VoiceOutput(
    val greeting: String? = null,
    val gainDb: Int = 3,
    val narrateSteps: Boolean = false,
    val gestures: Boolean = true,
    val headsetOnly: Boolean = false,
    val assistantGesture: Boolean = false,
) {
    fun save(context: Context) {
        val json = buildJsonObject {
            greeting?.let { put("greeting", it.trim().take(MAX_GREETING)) }
            put("narrate_steps", narrateSteps)
            put("gestures", gestures)
            put("headset_only", headsetOnly)
            put("assistant_gesture", assistantGesture)
            put("gain_db", gainDb.coerceIn(0, MAX_GAIN_DB))
        }
        context.getSharedPreferences("zephyr_audio", 0).edit().putString("output", json.toString()).apply()
    }

    fun opening(english: Boolean) = greeting ?: if (english) "I'm listening." else "Слушаю."

    companion object {
        fun read(context: Context): VoiceOutput =
            parse(context.getSharedPreferences("zephyr_audio", 0).getString("output", null).orEmpty())

        fun parse(json: String) = with(SettingsJsonCodecUtils) {
            val obj = parseObject(json)
            VoiceOutput(
                if ("greeting" in obj) obj.string("greeting").trim().take(MAX_GREETING) else null,
                obj.intClamped("gain_db", 3, 0, MAX_GAIN_DB),
                obj.boolean("narrate_steps", false),
                obj.boolean("gestures", true),
                obj.boolean("headset_only", false),
                obj.boolean("assistant_gesture", false),
            )
        }
    }
}

// One gain per utterance. Keep quiet speech linear, compress peaks smoothly above 80%
// and leave Android's device volume and every other application's audio untouched.
internal class VoiceGain(db: Int) {
    private val gain = 10f.pow(db.coerceIn(0, MAX_GAIN_DB) / 20f)

    private fun sample(input: Float): Float {
        val scaled = input * gain
        val excess = abs(scaled) - 0.8f
        if (excess <= 0f) return scaled
        return scaled.sign * (1f - 0.04f / (0.2f + excess))
    }

    fun amplify(samples: FloatArray) {
        if (gain == 1f) return
        for (i in samples.indices) samples[i] = sample(samples[i])
    }

    fun amplify(pcm: ByteArray) {
        if (gain == 1f) return
        for (i in 0 until pcm.lastIndex step 2) {
            val input = (pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)
            val output = (sample(input / 32768f) * 32768f).roundToInt().coerceIn(-32768, 32767)
            pcm[i] = output.toByte()
            pcm[i + 1] = (output shr 8).toByte()
        }
    }
}
