/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.fp6.doze

/** Sensors needed to tell whether the device is held. */
interface HoldSource {
    /** @return false if a sensor is missing or refused, nothing stays registered then */
    fun start(): Boolean

    fun stop()

    /** Must be called before [stop], which discards the measured values. */
    fun evaluate(nowMs: Long): HoldResult
}

interface Scheduler {
    fun schedule(delayMs: Long, action: () -> Unit)

    fun cancelAll()
}

/**
 * Keeps the clock on if the device is still held shortly before it would turn off.
 *
 * SystemUI shows a pulse for 6 s, or for 12 s if another request arrives meanwhile. That request is
 * sent at most once per pulse, and never late: after the clock turned off it would start a new one.
 * Without a clear result nothing is sent.
 *
 * Not thread safe. Has no Android dependencies so that it can be tested on the JVM.
 */
class PulseExtender(
    private val holdSource: HoldSource,
    private val scheduler: Scheduler,
    /** Milliseconds since boot including sleep. */
    private val clock: () -> Long,
    /** Only tells that something is shown while dozing, not that it is still our pulse. */
    private val isPulseDisplayActive: () -> Boolean,
    private val sendExtension: () -> Unit,
    private val onExtended: (requestedAtMs: Long) -> Unit,
    private val log: (String) -> Unit,
) {
    // Identifies the current request, tasks of earlier ones are ignored.
    private var requestId = 0
    private var pending = false
    private var measuring = false

    /** @param nowMs when the pulse was requested, all further times count from here */
    fun onPulseRequested(nowMs: Long) {
        cancel("new request")
        pending = true
        val id = requestId
        scheduler.schedule(SENSOR_START_MS) { if (id == requestId) startMeasuring(id, nowMs) }
    }

    fun cancel(reason: String) {
        if (pending) {
            finish()
            log("extension: skipped, $reason")
        }
    }

    private fun startMeasuring(id: Int, requestedAtMs: Long) {
        // Handler timers do not advance during suspend, so this may run much later than planned.
        val elapsedMs = clock() - requestedAtMs
        val problem =
            when {
                elapsedMs > LATEST_SENSOR_START_MS -> "sensor start late, after $elapsedMs ms"
                !isPulseDisplayActive() -> "clock not visible after $elapsedMs ms"
                !holdSource.start() -> "sensors not available"
                else -> null
            }
        if (problem != null) {
            cancel(problem)
            return
        }
        measuring = true
        // Registering takes time as well, only now the remaining delay is known.
        val delayMs = (requestedAtMs + DECISION_MS - clock()).coerceAtLeast(0)
        scheduler.schedule(delayMs) { if (id == requestId) decide(requestedAtMs) }
    }

    private fun decide(requestedAtMs: Long) {
        val result = holdSource.evaluate(clock())
        finish()
        val visible = isPulseDisplayActive()
        // Checked last, right before sending.
        val elapsedMs = clock() - requestedAtMs
        val problem =
            when {
                !result.held -> "not held"
                !result.uncovered -> "covered or proximity unknown"
                !visible -> "clock not visible"
                elapsedMs > LATEST_DECISION_MS -> "decision late"
                else -> null
            }
        if (problem == null) {
            sendExtension()
            onExtended(requestedAtMs)
        }
        val outcome = if (problem == null) "sent" else "skipped, $problem"
        log("extension: $outcome, after $elapsedMs ms, ${result.details}")
    }

    private fun finish() {
        requestId++
        pending = false
        scheduler.cancelAll()
        if (measuring) {
            measuring = false
            holdSource.stop()
        }
    }

    companion object {
        private const val SENSOR_START_MS = 2000L
        private const val LATEST_SENSOR_START_MS = 3000L
        private const val DECISION_MS = 5000L

        /** Leaves time for the request to arrive before the clock turns off after 6 s. */
        private const val LATEST_DECISION_MS = 5500L
    }
}
