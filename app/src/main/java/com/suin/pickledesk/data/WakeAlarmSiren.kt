package com.suin.pickledesk.data

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/** Local wake-alarm sound only; no emergency broadcast or system alert is sent. */
class WakeAlarmSiren(context: Context) {
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var track: AudioTrack? = null
    private var oldVolume: Int? = null
    @Synchronized fun start(maxVolume: Boolean = false) {
        stop()
        val rate = 22050
        val period = rate / 2
        val tone = (rate * .35).toInt()
        val samples = ShortArray(period) { i ->
            if (i >= tone) 0 else {
                val t = i.toDouble() / rate
                val ramp = minOf(1.0, i / 110.0, (tone - i) / 110.0)
                ((sin(2 * PI * 853 * t) + sin(2 * PI * 960 * t)) * 7200 * ramp).toInt().toShort()
            }
        }
        val created = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setLegacyStreamType(AudioManager.STREAM_ALARM).setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
        track = created
        try {
            check(created.state != AudioTrack.STATE_UNINITIALIZED)
            check(created.write(samples, 0, samples.size) == samples.size)
            check(created.state == AudioTrack.STATE_INITIALIZED)
            check(created.setLoopPoints(0, samples.size, -1) == AudioTrack.SUCCESS)
            if (maxVolume) runCatching {
                oldVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            }
            created.play()
        } catch (e: Exception) { stop(); throw e }
    }
    @Synchronized fun stop() {
        track?.let { runCatching { it.stop() }; runCatching { it.release() } }
        track = null
        oldVolume?.let { runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) } }
        oldVolume = null
    }
}
