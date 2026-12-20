package com.niki914.zafiro.app.trigger

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal class HeadsetUnavailable : IllegalStateException()

internal fun headsetType(type: Int) = when (type) {
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET -> true
    else -> false
}

/** Device IDs differ between the source and sink. Never treat a built-in microphone as a match. */
internal fun matchingMic(outputType: Int, inputType: Int, outputAddress: String, inputAddress: String): Boolean =
    headsetType(outputType) && outputType == inputType &&
        (inputAddress.isBlank() || outputAddress.isBlank() || inputAddress == outputAddress)

/** One lease for one live session. Let Android pair the communication sink with its microphone.
 * No global speaker, Bluetooth, audio mode, or volume changes. */
internal class HeadsetRoute(private val context: Context) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)
    @Volatile private var sink: AudioDeviceInfo? = null
    @Volatile private var closed = false
    private var release: (() -> Unit)? = null
    val selected get() = sink != null
    val source get() = if (selected) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
    val attributes get() = if (selected) headsetAttributes else speechAttributes

    suspend fun open(required: Boolean, lost: () -> Unit) {
        if (Build.VERSION.SDK_INT < 31) {
            if (required) throw HeadsetUnavailable()
            return
        }
        try {
            connect(required, lost)
        } catch (_: SecurityException) {
            throw HeadsetUnavailable()
        }
    }

    @RequiresApi(31)
    private suspend fun connect(required: Boolean, lost: () -> Unit) {
        val available = audio.availableCommunicationDevices.filter { headsetType(it.type) }
        val current = audio.communicationDevice
        val target = available.find { it.id == current?.id } ?: available.firstOrNull()
        if (target == null) {
            if (required) throw HeadsetUnavailable()
            return
        }
        if (audio.mode != AudioManager.MODE_NORMAL || !audio.setCommunicationDevice(target)) throw HeadsetUnavailable()
        release = { audio.clearCommunicationDevice() }
        val ready = withTimeoutOrNull(4000) {
            while (audio.communicationDevice?.id != target.id) delay(50)
            true
        }
        if (ready != true) throw HeadsetUnavailable()
        sink = target
        val listener = AudioManager.OnCommunicationDeviceChangedListener {
            if (sink != null && !connected()) lost()
        }
        audio.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener)
        release = {
            try { audio.removeOnCommunicationDeviceChangedListener(listener) }
            finally { audio.clearCommunicationDevice() }
        }
        if (!connected()) throw HeadsetUnavailable()
    }

    private fun connected(): Boolean {
        val expected = sink ?: return false
        return Build.VERSION.SDK_INT >= 31 && runCatching { audio.communicationDevice?.id == expected.id }.getOrDefault(false)
    }

    private fun matches(input: AudioDeviceInfo?): Boolean {
        val target = sink ?: return true
        if (input == null || !input.isSource) return false
        return matchingMic(target.type, input.type, target.address, input.address)
    }

    fun prepare(mic: AudioRecord) {
        if (!selected) return
        // Some devices expose the input endpoint only after the recorder starts.
        val input = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).singleOrNull { matches(it) }
        if (input != null) mic.setPreferredDevice(input)
    }

    suspend fun verify(mic: AudioRecord) {
        if (!selected) return
        val ready = withTimeoutOrNull(2000) {
            while (!matches(mic.routedDevice)) delay(40)
            true
        }
        if (ready != true || !connected()) throw HeadsetUnavailable()
    }

    fun checkInput(mic: AudioRecord) {
        if (selected && !matches(mic.routedDevice)) throw HeadsetUnavailable()
    }

    fun checkOutput(track: AudioTrack? = null) {
        if (closed) throw HeadsetUnavailable()
        val target = sink ?: return
        if (!connected() || (track != null && !track.setPreferredDevice(target))) throw HeadsetUnavailable()
    }

    override fun close() {
        closed = true
        val action = release
        release = null
        sink = null
        runCatching { action?.invoke() }
    }

    private companion object {
        val headsetAttributes by lazy {
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        }
    }
}
