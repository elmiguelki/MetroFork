package com.metrolist.shared.playback.automix

import com.metrolist.shared.playback.MixTempo
import com.metrolist.shared.playback.pulseRatio
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sign
import kotlin.math.sqrt

/** The outgoing song's tempo moves over this long before the blend. */
private const val RAMP_SECONDS = 6.0

/** The incoming song takes this much of a tempo difference alone, as the log of its speed. The outgoing one takes the rest. */
private const val INCOMING_SHARE = 0.06

/**
 * Brings the outgoing song towards the incoming one's tempo: from [start] its speed goes from 1 to [speed] over [ramp]
 * seconds and stays there. Times are seconds, on the output's clock or in the song itself; both agree up to [start].
 */
internal class OutgoingWarp(
    val start: Double,
    private val ramp: Double,
    val speed: Double,
) {
    private val bend = (speed - 1) / (2 * ramp)
    private val rampSource = ramp * (1 + speed) / 2

    fun source(output: Double): Double {
        val elapsed = output - start
        return when {
            elapsed <= 0 -> output
            elapsed < ramp -> output + bend * elapsed * elapsed
            else -> start + rampSource + (elapsed - ramp) * speed
        }
    }

    fun output(source: Double): Double {
        val elapsed = source - start
        return when {
            elapsed <= 0 -> source
            elapsed < rampSource -> start + (sqrt(1 + 4 * bend * elapsed) - 1) / (2 * bend)
            else -> start + ramp + (elapsed - rampSource) / speed
        }
    }

    /** The song's beats as they are heard. */
    fun warp(tempo: MixTempo) =
        MixTempo(
            tempo.bpm?.times(speed),
            tempo.beats.map(::output).toDoubleArray(),
            tempo.downbeats.map(::output).toDoubleArray(),
            songSeconds = 0.0,
            partial = true,
        )

    companion object {
        /** Null when the incoming song can follow alone. [blendStart] is where the outgoing song starts to blend. */
        fun between(
            outgoingBpm: Double?,
            incomingBpm: Double?,
            blendStart: Double,
        ): OutgoingWarp? {
            val (outgoingBeats, incomingBeats) = pulseRatio(outgoingBpm, incomingBpm) ?: return null
            val needed = ln(outgoingBpm!! * incomingBeats / (incomingBpm!! * outgoingBeats))
            if (abs(needed) <= INCOMING_SHARE) return null
            val speed = exp(needed.sign * INCOMING_SHARE - needed)
            val ramp = minOf(RAMP_SECONDS, blendStart / 2)
            if (ramp < 1) return null
            return OutgoingWarp(blendStart - ramp * (1 + speed) / 2, ramp, speed)
        }
    }
}
