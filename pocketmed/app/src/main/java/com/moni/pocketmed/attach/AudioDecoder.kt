package com.moni.pocketmed.attach

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Decodes MP3, M4A/AAC, OGG (Vorbis/Opus), FLAC and WAV with the platform MediaCodec into
 * 16 kHz mono 16-bit PCM — the input format the model's audio encoder expects.
 */
object AudioDecoder {

    data class Decoded(val pcm: ShortArray, val seconds: Int, val truncated: Boolean)

    suspend fun decode(context: Context, uri: Uri, maxSeconds: Int): Decoded {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw UnsupportedAttachmentException("No audio track found in this file")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val codec = MediaCodec.createDecoderByType(mime)
            val chunks = mutableListOf<ShortArray>()
            var samples = 0L
            var truncated = false
            try {
                codec.configure(fmt, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                of.getInteger(MediaFormat.KEY_PCM_ENCODING) != android.media.AudioFormat.ENCODING_PCM_16BIT
                            ) throw UnsupportedAttachmentException("Unsupported PCM encoding in this audio file")
                        }
                        outIdx >= 0 -> {
                            val out = codec.getOutputBuffer(outIdx)!!
                            val bytes = ByteArray(info.size)
                            out.position(info.offset); out.get(bytes)
                            codec.releaseOutputBuffer(outIdx, false)
                            if (bytes.isNotEmpty()) {
                                val s = Wav.bytesToShortsLE(bytes)
                                chunks += s
                                samples += s.size / channels.coerceAtLeast(1)
                                if (samples > maxSeconds.toLong() * rate) { truncated = true; outputDone = true }
                            }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            var mono = Wav.downmix(Wav.concat(chunks), channels)
            val maxSamples = maxSeconds * rate
            if (mono.size > maxSamples) mono = mono.copyOf(maxSamples)
            val pcm = Wav.resample(mono, rate)
            return Decoded(pcm, (pcm.size / Wav.SAMPLE_RATE).coerceAtLeast(1), truncated)
        } catch (e: UnsupportedAttachmentException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UnsupportedAttachmentException("Could not decode this audio file (${e.message ?: e.javaClass.simpleName})")
        } finally {
            ex.release()
        }
    }
}
