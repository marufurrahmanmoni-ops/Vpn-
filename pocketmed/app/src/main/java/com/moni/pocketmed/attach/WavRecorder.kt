package com.moni.pocketmed.attach

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Records 16 kHz mono PCM from the microphone. The caller holds RECORD_AUDIO. */
class WavRecorder(private val maxSeconds: Int = MAX_SECONDS) {

    @Volatile private var stopRequested = false

    fun stop() { stopRequested = true }

    /** Records until [stop] or [maxSeconds]; [onLevel] receives 0..1 peaks for a level meter. */
    @SuppressLint("MissingPermission")
    suspend fun record(onLevel: (Float, Int) -> Unit): ShortArray = withContext(Dispatchers.IO) {
        stopRequested = false
        val minBuf = AudioRecord.getMinBufferSize(Wav.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, Wav.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192),
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw UnsupportedAttachmentException("Microphone is unavailable")
        }
        val chunks = mutableListOf<ShortArray>()
        var total = 0
        try {
            rec.startRecording()
            val buf = ShortArray(1600)
            while (isActive && !stopRequested && total < maxSeconds * Wav.SAMPLE_RATE) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                chunks += buf.copyOf(n)
                total += n
                var peak = 0
                for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buf[i].toInt()))
                onLevel(peak / 32768f, total / Wav.SAMPLE_RATE)
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        Wav.concat(chunks)
    }

    companion object { const val MAX_SECONDS = 30 }
}
