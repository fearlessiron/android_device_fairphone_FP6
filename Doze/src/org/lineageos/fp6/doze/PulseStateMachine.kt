/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.fp6.doze

/**
 * Decides whether a lift may trigger a doze pulse.
 *
 * All times are milliseconds since boot including sleep. Lockouts are stored as points in time
 * instead of timers, because Handler timers do not advance while the device is suspended.
 *
 * Not thread safe. Has no Android dependencies so that it can be tested on the JVM.
 */
class PulseStateMachine(
    private val trigger: LiftTrigger,
    private val sendPulse: () -> Unit,
    /** Whether a pulse is visible, not necessarily one requested here. */
    private val isPulseDisplayActive: () -> Boolean,
    private val log: (String) -> Unit,
) {
    enum class State {
        /** Not listening for lifts. */
        DISABLED,
        /** Listening, but lifts are dropped until the lockout ends. */
        COOLDOWN,
        /** The next lift triggers a pulse. */
        ARMED,
    }

    private var interactive = true
    private var eligible = false
    private var registered = false
    private var registrationId = 0
    private var lockedUntilMs = Long.MIN_VALUE
    private var lockReason = ""

    /** @param eligible whether the current user's settings allow lift to pulse */
    fun start(nowMs: Long, interactive: Boolean, eligible: Boolean) {
        this.interactive = interactive
        this.eligible = eligible
        update(nowMs, "start")
    }

    fun onScreenOff(nowMs: Long, eligible: Boolean) {
        // A repeated SCREEN_OFF must not touch a running lockout.
        if (interactive) {
            lock(nowMs + SCREEN_OFF_LOCKOUT_MS, "SCREEN_OFF")
        }
        interactive = false
        this.eligible = eligible
        update(nowMs, "SCREEN_OFF")
    }

    fun onScreenOn(nowMs: Long) {
        interactive = true
        update(nowMs, "SCREEN_ON")
    }

    fun onConditionsChanged(nowMs: Long, eligible: Boolean, reason: String) {
        this.eligible = eligible
        update(nowMs, reason)
    }

    /**
     * @param eventMs when the sensor detected the lift, decides whether it falls into a lockout
     * @param nowMs when the lift was delivered, start of the lockout after a pulse
     * @return whether a pulse was requested
     */
    fun onLift(eventMs: Long, nowMs: Long, registrationId: Int): Boolean {
        if (!registered || registrationId != this.registrationId) {
            log("lift dropped: stale registration $registrationId")
            return false
        }
        if (eventMs < lockedUntilMs) {
            log(
                "lift dropped: $lockReason lockout, " +
                    "event ${lockedUntilMs - eventMs} ms before expiry"
            )
            return false
        }
        // A pulse may outlast the lockout, for example after a touch. Another request would not
        // show anything new, but the lockout would swallow the next real lift.
        if (isPulseDisplayActive()) {
            log("lift dropped: display already on")
            return false
        }
        lock(nowMs + PULSE_LOCKOUT_MS, "PULSE")
        sendPulse()
        log("state ${describe(nowMs)}: pulse requested")
        return true
    }

    /** @param requestedAtMs when the pulse that now stays longer was requested */
    fun onPulseExtended(requestedAtMs: Long) {
        lock(requestedAtMs + EXTENDED_PULSE_LOCKOUT_MS, "PULSE")
    }

    fun stateAt(nowMs: Long): State =
        when {
            !registered -> State.DISABLED
            nowMs < lockedUntilMs -> State.COOLDOWN
            else -> State.ARMED
        }

    private fun lock(untilMs: Long, reason: String) {
        lockedUntilMs = untilMs
        lockReason = reason
    }

    private fun update(nowMs: Long, reason: String) {
        val wanted = !interactive && eligible
        if (wanted && !registered) {
            registered = trigger.register(++registrationId)
        } else if (!wanted && registered) {
            registered = false
            trigger.unregister()
        }
        log("state ${describe(nowMs)}: $reason, interactive=$interactive eligible=$eligible")
    }

    private fun describe(nowMs: Long): String {
        val state = stateAt(nowMs)
        return if (state == State.COOLDOWN) "$state until $lockedUntilMs ms" else state.name
    }

    companion object {
        /** Lifts right after the screen turned off are usually the device being put down. */
        const val SCREEN_OFF_LOCKOUT_MS = 2500L

        /**
         * Meant to outlast the clock, because a lift while it is visible would extend it. Only
         * [PulseExtender] may do that. Starts with the request, so a slow display may exceed it
         * slightly.
         */
        const val PULSE_LOCKOUT_MS = 7000L

        /**
         * Replaces [PULSE_LOCKOUT_MS] once the clock was extended, also counted from the first
         * request. Leaves some time to put the device down after the clock turned off.
         */
        const val EXTENDED_PULSE_LOCKOUT_MS = 14_000L
    }
}
