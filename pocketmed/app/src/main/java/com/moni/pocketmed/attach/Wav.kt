package com.moni.pocketmed.attach

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PCM helpers shared by the recorder and the decoder. Pure Kotlin (unit-tested). */
object Wav {
    const val SAMPLE_RATE = 16_000

    fun encode(pcm16Mono: ShortArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val dataLen = pcm16Mono.size * 2
        val bb = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + dataLen); bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(sampleRate); bb.putInt(sampleRate * 2); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(dataLen)
        pcm16Mono.forEach { bb.putShort(it) }
        return bb.array()
    }

    /** Interleaved 16-bit PCM with [channels] channels → mono by averaging. */
    fun downmix(interleaved: ShortArray, channels: Int): ShortArray {
        if (channels <= 1) return interleaved
        val frames = interleaved.size / channels
        return ShortArray(frames) { f ->
            var sum = 0
            for (c in 0 until channels) sum += interleaved[f * channels + c]
            (sum / channels).toShort()
        }
    }

    /** Linear-interpolation resampler. Adequate for speech recognition input. */
    fun resample(input: ShortArray, fromRate: Int, toRate: Int = SAMPLE_RATE): ShortArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val outLen = (input.size.toLong() * toRate / fromRate).toInt()
        val ratio = fromRate.toDouble() / toRate
        return ShortArray(outLen) { i ->
            val pos = i * ratio
            val i0 = pos.toInt().coerceAtMost(input.size - 1)
            val i1 = (i0 + 1).coerceAtMost(input.size - 1)
            val frac = pos - i0
            (input[i0] * (1 - frac) + input[i1] * frac).toInt().toShort()
        }
    }

    fun concat(chunks: List<ShortArray>): ShortArray {
        val out = ShortArray(chunks.sumOf { it.size })
        var o = 0
        chunks.forEach { it.copyInto(out, o); o += it.size }
        return out
    }

    fun bytesToShortsLE(bytes: ByteArray, len: Int = bytes.size): ShortArray {
        val sb = ByteBuffer.wrap(bytes, 0, len).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(sb.remaining()).also { sb.get(it) }
    }

    @Suppress("unused")
    fun toBytes(shorts: ShortArray): ByteArray = ByteArrayOutputStream().apply {
        val bb = ByteBuffer.allocate(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        shorts.forEach { bb.putShort(it) }
        write(bb.array())
    }.toByteArray()
}
