/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.fp6.doze

import java.util.Locale
import kotlin.math.sqrt

/**
 * @property held whether the device moved like in a hand until the end
 * @property uncovered whether the proximity sensor last reported far
 * @property details measured values for the log
 */
data class HoldResult(val held: Boolean, val uncovered: Boolean, val details: String)

/**
 * Tells a device in a hand from one lying still, and whether its proximity sensor is covered.
 *
 * One instance per measurement, so that no value of an earlier one can count.
 *
 * Not thread safe. Has no Android dependencies so that it can be tested on the JVM.
 */
class HoldDetector(private val proximityMaxRange: Float) {
    private class Sample(val timestampNs: Long, val x: Double, val y: Double, val z: Double)

    private val samples = mutableListOf<Sample>()
    private var proximity: Float? = null

    /** @param timestampNs when the sensor measured it, in nanoseconds since boot */
    fun onAcceleration(timestampNs: Long, x: Float, y: Float, z: Float) {
        if (x.isFinite() && y.isFinite() && z.isFinite()) {
            samples += Sample(timestampNs, x.toDouble(), y.toDouble(), z.toDouble())
        }
    }

    fun onProximity(distance: Float) {
        proximity = distance.takeIf { it.isFinite() }
    }

    /** Judges the last second before [nowMs]. Without enough samples the device is not held. */
    fun evaluate(nowMs: Long): HoldResult {
        val endNs = nowMs * NANOS_PER_MILLI
        val middleNs = endNs - HALF_NS
        val first = samples.filter { it.timestampNs in (middleNs - HALF_NS) until middleNs }
        val second = samples.filter { it.timestampNs in middleNs until endNs }
        val times = (first + second).map { it.timestampNs }
        val coverageNs = if (times.isEmpty()) 0L else times.max() - times.min()
        val firstDeviation = deviation(first)
        val secondDeviation = deviation(second)

        // Both halves have to move, otherwise putting the device down would count as holding it.
        val held =
            minOf(first.size, second.size) >= MIN_SAMPLES_PER_HALF &&
                coverageNs >= MIN_COVERAGE_NS &&
                minOf(firstDeviation, secondDeviation) >= HELD_THRESHOLD
        val uncovered = proximity?.let { it >= proximityMaxRange } ?: false
        return HoldResult(
            held,
            uncovered,
            "deviation %.3f/%.3f m/s2, samples %d/%d over %d ms, proximity %s"
                .format(
                    Locale.ROOT,
                    firstDeviation,
                    secondDeviation,
                    first.size,
                    second.size,
                    coverageNs / NANOS_PER_MILLI,
                    proximity ?: "unknown",
                ),
        )
    }

    /** Square root of the summed variances of all axes, independent of gravity's direction. */
    private fun deviation(samples: List<Sample>): Double =
        if (samples.isEmpty()) {
            0.0
        } else {
            sqrt(
                variance(samples.map { it.x }) +
                    variance(samples.map { it.y }) +
                    variance(samples.map { it.z })
            )
        }

    private fun variance(values: List<Double>): Double {
        val mean = values.average()
        return values.sumOf { (it - mean) * (it - mean) } / values.size
    }

    companion object {
        /**
         * In m/s2. A device lying still stayed below 0.04, one held as still as possible above
         * 0.07.
         */
        const val HELD_THRESHOLD = 0.05
        private const val MIN_SAMPLES_PER_HALF = 10
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val HALF_NS = 500 * NANOS_PER_MILLI
        private const val MIN_COVERAGE_NS = 750 * NANOS_PER_MILLI
    }
}
