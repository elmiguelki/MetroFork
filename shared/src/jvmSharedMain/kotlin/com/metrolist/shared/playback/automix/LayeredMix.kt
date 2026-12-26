package com.metrolist.shared.playback.automix

import com.metrolist.shared.playback.mix.AUTO_BASS_HZ
import org.metrolist.beatweave.MixCancelledException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val FFT_SIZE = 2048
private const val HOP = FFT_SIZE / 4
private const val BINS = FFT_SIZE / 2 + 1

/** Notes last across frames and hits spread across bins, so a median along each direction tells them apart. */
private const val TIME_MEDIAN = 17
private const val BIN_MEDIAN = 31

private const val LEAD_LOW_HZ = 200.0
private const val LEAD_HIGH_HZ = 8000.0

/** How loud each part of a song plays, from 0 to 1. Together the parts are the whole song. */
internal class LayerGains(
    val drums: Double,
    val bass: Double,
    /** What is in the middle of the stereo image: the voice, and often a lead instrument. */
    val lead: Double,
    /** The other instruments. */
    val rest: Double,
)

/** When each part of the two songs changes over, on the blend's time from 0 to 1. */
internal enum class LayerRecipe {
    /** The beats and keys agree: drums and instruments overlap, the basses swap halfway and the voices take turns. */
    MATCHED {
        override fun outgoing(
            u: Double,
            beat: Double,
        ) = LayerGains(down(u, 0.25, 1.0), down(u, 0.5 - beat, 0.5), down(u, 0.2, 0.5), down(u, 0.4, 1.0))

        override fun incoming(
            u: Double,
            beat: Double,
        ) = LayerGains(up(u, 0.0, 0.75), up(u, 0.5 - beat, 0.5), up(u, 0.45, 0.65), up(u, 0.0, 0.6))
    },

    /** The keys clash, so only the drums overlap. */
    CLASHING {
        override fun outgoing(
            u: Double,
            beat: Double,
        ) = LayerGains(down(u, 0.25, 1.0), down(u, 0.5 - beat, 0.5), down(u, 0.2, 0.5), down(u, 0.3, 0.55))

        override fun incoming(
            u: Double,
            beat: Double,
        ) = LayerGains(up(u, 0.0, 0.75), up(u, 0.5 - beat, 0.5), up(u, 0.5, 0.7), up(u, 0.45, 0.7))
    },

    /** The beats don't meet, so the drums and basses never play together. */
    UNMATCHED {
        override fun outgoing(
            u: Double,
            beat: Double,
        ) = LayerGains(down(u, 0.2, 0.5), down(u, 0.3, 0.5), down(u, 0.2, 0.6), down(u, 0.3, 1.0))

        override fun incoming(
            u: Double,
            beat: Double,
        ) = LayerGains(up(u, 0.5, 0.75), up(u, 0.5, 0.65), up(u, 0.5, 0.8), up(u, 0.0, 0.7))
    }, ;

    /** [beat] is the length of one beat of the blend. */
    abstract fun outgoing(
        u: Double,
        beat: Double,
    ): LayerGains

    abstract fun incoming(
        u: Double,
        beat: Double,
    ): LayerGains
}

private fun up(
    u: Double,
    from: Double,
    to: Double,
) = sin(PI / 2 * ((u - from) / (to - from)).coerceIn(0.0, 1.0))

private fun down(
    u: Double,
    from: Double,
    to: Double,
) = cos(PI / 2 * ((u - from) / (to - from)).coerceIn(0.0, 1.0))

/**
 * Plays [audio] (interleaved stereo) with a separate gain for each of its parts, in place. [gains] gives them at a frame.
 *
 * The parts are estimates from a spectrogram, not studio stems: hits against held notes, and the middle of the stereo image
 * against its sides. Each bin is shared between them and none is lost, so equal gains return the original samples.
 */
internal fun applyLayers(
    audio: FloatArray,
    sampleRate: Int,
    isCancelled: () -> Boolean,
    gains: (Long) -> LayerGains,
) {
    val frames = audio.size / 2
    val fft = Fft(FFT_SIZE)
    val window = DoubleArray(FFT_SIZE) { sqrt(0.5 - 0.5 * cos(2 * PI * it / FFT_SIZE)) }
    val bassBins = DoubleArray(BINS) { share(it, sampleRate, AUTO_BASS_HZ * 1.3, AUTO_BASS_HZ * 0.8) }
    val leadBins =
        DoubleArray(BINS) {
            share(it, sampleRate, LEAD_LOW_HZ * 0.8, LEAD_LOW_HZ * 1.3) *
                share(it, sampleRate, LEAD_HIGH_HZ * 1.2, LEAD_HIGH_HZ)
        }
    val half = TIME_MEDIAN / 2

    // Only the frames around the current one are kept. A slot holds frame number % TIME_MEDIAN.
    val real = Array(TIME_MEDIAN) { DoubleArray(FFT_SIZE) }
    val imaginary = Array(TIME_MEDIAN) { DoubleArray(FFT_SIZE) }
    val magnitude = Array(TIME_MEDIAN) { FloatArray(BINS) }
    val center = Array(TIME_MEDIAN) { FloatArray(BINS) }
    val output = DoubleArray(FFT_SIZE * 2)
    val across = SlidingMedian(BIN_MEDIAN)
    val hits = FloatArray(BINS)
    val sorted = FloatArray(TIME_MEDIAN)

    fun load(index: Int) {
        val slot = index.mod(TIME_MEDIAN)
        val x = real[slot]
        val y = imaginary[slot]
        val from = (index - 3) * HOP
        for (i in 0 until FFT_SIZE) {
            val at = from + i
            val inside = at in 0 until frames
            // Both channels are real, so one transform holds the two.
            x[i] = if (inside) audio[2 * at] * window[i] else 0.0
            y[i] = if (inside) audio[2 * at + 1] * window[i] else 0.0
        }
        fft.forward(x, y)
        for (bin in 0 until BINS) {
            val mirror = (FFT_SIZE - bin) % FFT_SIZE
            val leftRe = (x[bin] + x[mirror]) / 2
            val leftIm = (y[bin] - y[mirror]) / 2
            val rightRe = (y[bin] + y[mirror]) / 2
            val rightIm = (x[mirror] - x[bin]) / 2
            val energy = leftRe * leftRe + leftIm * leftIm + rightRe * rightRe + rightIm * rightIm
            magnitude[slot][bin] = sqrt(energy).toFloat()
            val same = if (energy > 1e-12) (2 * (leftRe * rightRe + leftIm * rightIm) / energy).coerceIn(0.0, 1.0) else 0.0
            center[slot][bin] = (same * same).toFloat()
        }
    }

    // The input is overwritten a window behind what is still to be read.
    val last = (frames + FFT_SIZE) / HOP
    for (index in -half until half) load(index)
    for (index in 0..last) {
        if (index % 16 == 0 && isCancelled()) throw MixCancelledException()
        load(index + half)
        val slot = index.mod(TIME_MEDIAN)
        val x = real[slot]
        val y = imaginary[slot]
        val from = (index - 3) * HOP
        val gain = gains((from + FFT_SIZE / 2).toLong())
        across.filter(magnitude[slot], hits)
        for (bin in 0 until BINS) {
            for (i in 0 until TIME_MEDIAN) sorted[i] = magnitude[i][bin]
            sorted.sort()
            val held = sorted[half].toDouble()
            val hit = hits[bin].toDouble()
            val drums = (hit * hit) / (hit * hit + held * held + 1e-12)
            val lead = center[slot][bin] * leadBins[bin]
            val upper = drums * gain.drums + (1 - drums) * (lead * gain.lead + (1 - lead) * gain.rest)
            val factor = bassBins[bin] * gain.bass + (1 - bassBins[bin]) * upper
            x[bin] *= factor
            y[bin] *= factor
            if (bin in 1 until FFT_SIZE / 2) {
                x[FFT_SIZE - bin] *= factor
                y[FFT_SIZE - bin] *= factor
            }
        }
        fft.inverse(x, y)
        for (i in 0 until FFT_SIZE) {
            // The squared windows add up to two at a quarter hop.
            output[2 * i] += x[i] * window[i] / 2
            output[2 * i + 1] += y[i] * window[i] / 2
        }
        for (i in 0 until HOP) {
            val at = from + i
            if (at !in 0 until frames) continue
            audio[2 * at] = output[2 * i].toFloat()
            audio[2 * at + 1] = output[2 * i + 1].toFloat()
        }
        output.copyInto(output, 0, 2 * HOP)
        output.fill(0.0, 2 * (FFT_SIZE - HOP))
    }
}

/** A bin's place on a slope from [none] Hz, where it is 0, to [all] Hz, where it is 1. */
private fun share(
    bin: Int,
    sampleRate: Int,
    none: Double,
    all: Double,
) = ((bin.toDouble() * sampleRate / FFT_SIZE - none) / (all - none)).coerceIn(0.0, 1.0)

/** The median of [size] values around each one; the ends repeat. */
private class SlidingMedian(
    private val size: Int,
) {
    private val sorted = FloatArray(size)

    fun filter(
        input: FloatArray,
        output: FloatArray,
    ) {
        val half = size / 2
        for (i in 0 until size) sorted[i] = input[(i - half).coerceAtLeast(0)]
        sorted.sort()
        for (i in input.indices) {
            output[i] = sorted[half]
            replace(input[(i - half).coerceAtLeast(0)], input[(i + half + 1).coerceAtMost(input.lastIndex)])
        }
    }

    private fun replace(
        old: Float,
        new: Float,
    ) {
        var i = sorted.binarySearch(old)
        while (i < size - 1 && sorted[i + 1] < new) sorted[i] = sorted[++i]
        while (i > 0 && sorted[i - 1] > new) sorted[i] = sorted[--i]
        sorted[i] = new
    }
}

/** An in-place complex transform of [size] points, a power of two. */
private class Fft(
    private val size: Int,
) {
    private val cosines = DoubleArray(size / 2) { cos(2 * PI * it / size) }
    private val sines = DoubleArray(size / 2) { sin(2 * PI * it / size) }

    fun forward(
        re: DoubleArray,
        im: DoubleArray,
    ) {
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var length = 2
        while (length <= size) {
            val step = size / length
            for (start in 0 until size step length) {
                for (k in 0 until length / 2) {
                    val a = start + k
                    val b = a + length / 2
                    val c = cosines[k * step]
                    val s = sines[k * step]
                    val x = re[b] * c + im[b] * s
                    val y = im[b] * c - re[b] * s
                    re[b] = re[a] - x
                    im[b] = im[a] - y
                    re[a] += x
                    im[a] += y
                }
            }
            length *= 2
        }
    }

    fun inverse(
        re: DoubleArray,
        im: DoubleArray,
    ) {
        // Swapping the parts turns the forward transform around.
        forward(im, re)
        for (i in 0 until size) {
            re[i] /= size
            im[i] /= size
        }
    }
}
