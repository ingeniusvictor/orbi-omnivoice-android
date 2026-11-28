package com.orbiecosystem.omnivoice

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Offline waveform-similarity overlap-add. Preview and saved WAV use identical samples.
 * Speed 1 returns an unchanged copy; no gain, pitch shift or silence cutting.
 */
object VoiceTempo {
    fun render(input: FloatArray, rate: Int, speed: Float): FloatArray {
        require(rate in 8000..192000 && speed in 0.75f..1.25f)
        require(input.isNotEmpty() && input.size.toLong() <= rate.toLong() * 60)
        if (abs(speed - 1f) < 0.0001f) return input.copyOf()
        val target = (input.size / speed.toDouble()).roundToInt().coerceAtLeast(1)
        val window = (rate * 0.040).roundToInt().coerceAtLeast(32)
        val hop = window / 2
        val search = (rate * 0.012).roundToInt()
        if (input.size < window * 2) {
            // Very short clips: do not silently introduce pitch shifting.
            error("Audio demasiado corto para ajustar tempo sin alterar el tono.")
        }
        val out = FloatArray(target)
        val initial = min(window, target)
        input.copyInto(out, 0, 0, initial)
        var pos = hop
        while (pos < target) {
            val expected = (pos * speed.toDouble()).roundToInt()
            val maxStart = input.size - window
            val center = expected.coerceIn(0, maxStart)
            val lo = max(0, center - search)
            val hi = min(maxStart, center + search)
            val overlap = min(hop, target - pos)
            var best = center
            var bestScore = -Double.MAX_VALUE
            // Subsample correlation search, then apply a full-resolution linear crossfade.
            val stride = max(1, rate / 8000)
            var candidate = lo
            while (candidate <= hi) {
                var cross = 0.0
                var a2 = 0.0
                var b2 = 0.0
                var j = 0
                while (j < overlap) {
                    val a = out[pos + j].toDouble()
                    val b = input[candidate + j].toDouble()
                    cross += a * b; a2 += a * a; b2 += b * b
                    j += stride
                }
                val correlation = if (a2 > 1e-9 && b2 > 1e-9) cross / sqrt(a2 * b2) else 0.0
                val score = correlation - 0.015 * abs(candidate - center).toDouble() / max(1, search)
                if (score > bestScore) { bestScore = score; best = candidate }
                candidate += stride
            }
            val count = min(window, target - pos)
            for (j in 0 until count) {
                val v = input[best + j]
                if (j < overlap) {
                    val alpha = j.toFloat() / max(1, overlap - 1)
                    out[pos+j] = out[pos+j] * (1f-alpha) + v*alpha
                } else out[pos+j] = v
            }
            pos += hop
        }
        // Preserve the natural endpoint rather than a repeated partial grain.
        val fade = min((rate * 0.012).roundToInt(), out.size / 4)
        for (i in 0 until fade) out[out.lastIndex-i] *= i.toFloat() / max(1, fade-1)
        return out
    }
}
