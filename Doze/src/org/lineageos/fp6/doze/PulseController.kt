/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.fp6.doze

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.AmbientDisplayConfiguration
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Display

internal const val TAG = "FP6Doze"

/** Connects screen state, settings and sensors to [PulseStateMachine] and [PulseExtender]. */
class PulseController(private val context: Context) {
    // Everything runs on the main thread.
    private val handler = Handler(Looper.getMainLooper())
    private val powerManager = context.getSystemService(PowerManager::class.java)!!
    private val displayManager = context.getSystemService(DisplayManager::class.java)!!
    private val ambientConfig = AmbientDisplayConfiguration(context)
    private val wakeLock =
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:pulse").apply {
            setReferenceCounted(false)
        }
    private val stateMachine =
        PulseStateMachine(
            TiltTrigger(context, handler, ::onTilt),
            ::sendPulse,
            ::isPulseDisplayActive,
            ::log,
        )
    private val extender =
        PulseExtender(
            HoldSensors(context, handler),
            DefaultDisplayWatcher(displayManager, handler),
            HandlerScheduler(handler),
            SystemClock::elapsedRealtime,
            ::isPulseDisplayActive,
            // Needs no wake lock, SystemUI holds one while the clock is visible.
            ::broadcastPulse,
            stateMachine::onPulseExtended,
            ::log,
        )

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val now = SystemClock.elapsedRealtime()
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> stateMachine.onScreenOff(now, isEligible())
                    Intent.ACTION_SCREEN_ON -> {
                        extender.cancel("SCREEN_ON")
                        stateMachine.onScreenOn(now)
                    }
                    Intent.ACTION_USER_SWITCHED -> {
                        extender.cancel("user switched")
                        stateMachine.onConditionsChanged(now, isEligible(), "user switched")
                    }
                }
            }
        }

    private val settingsObserver =
        object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                val eligible = isEligible()
                if (!eligible) {
                    extender.cancel("settings changed")
                }
                stateMachine.onConditionsChanged(
                    SystemClock.elapsedRealtime(),
                    eligible,
                    "settings changed",
                )
            }
        }

    fun start() {
        // Listen before reading the current state, so that no change is missed in between.
        context.registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_SWITCHED)
            },
            Context.RECEIVER_NOT_EXPORTED,
        )
        OBSERVED_SETTINGS.forEach {
            context.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(it),
                false /* notifyForDescendants */,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        stateMachine.start(
            SystemClock.elapsedRealtime(),
            powerManager.isInteractive,
            isEligible(),
        )
    }

    private fun isEligible(): Boolean {
        val user = ActivityManager.getCurrentUser()
        return ambientConfig.pickupGestureEnabled(user) && !ambientConfig.alwaysOnEnabled(user)
    }

    private fun onTilt(registrationId: Int, sensorTimestampNs: Long) {
        val delayMs = (SystemClock.elapsedRealtimeNanos() - sensorTimestampNs) / NANOS_PER_MILLI
        log("tilt: sensor timestamp $sensorTimestampNs, delivered after $delayMs ms")
        val now = SystemClock.elapsedRealtime()
        if (stateMachine.onLift(sensorTimestampNs / NANOS_PER_MILLI, now, registrationId)) {
            extender.onPulseRequested(now)
        }
    }

    /** SystemUI turns the display fully on for a pulse, while the device stays non-interactive. */
    private fun isPulseDisplayActive(): Boolean =
        !powerManager.isInteractive &&
            displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON

    /**
     * Runs inside the sensor callback. The system keeps the device awake until the callback
     * returns, from then on the wake lock bridges the time until SystemUI takes over.
     */
    private fun sendPulse() {
        // Never released early, further tilts of the same lift must not shorten it.
        wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        broadcastPulse()
    }

    private fun broadcastPulse() {
        // SystemUI only listens as the system user.
        context.sendBroadcastAsUser(
            Intent(ACTION_DOZE_PULSE).setPackage(SYSTEMUI_PACKAGE),
            UserHandle.SYSTEM,
        )
    }

    private fun log(message: String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "[${SystemClock.elapsedRealtimeNanos()}] $message")
        }
    }

    private class DefaultDisplayWatcher(
        private val displayManager: DisplayManager,
        private val handler: Handler,
    ) : DisplayWatcher {
        private var listener: DisplayManager.DisplayListener? = null

        override fun start(onChanged: () -> Unit) {
            stop()
            val newListener =
                object : DisplayManager.DisplayListener {
                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) {
                            onChanged()
                        }
                    }

                    override fun onDisplayAdded(displayId: Int) {}

                    override fun onDisplayRemoved(displayId: Int) {}
                }
            listener = newListener
            displayManager.registerDisplayListener(newListener, handler)
        }

        override fun stop() {
            listener?.let { displayManager.unregisterDisplayListener(it) }
            listener = null
        }
    }

    /** Only removes its own tasks, the handler is shared. */
    private class HandlerScheduler(private val handler: Handler) : Scheduler {
        private val token = Any()

        override fun schedule(delayMs: Long, action: () -> Unit) {
            handler.postDelayed(action, token, delayMs)
        }

        override fun cancelAll() = handler.removeCallbacksAndMessages(token)
    }

    companion object {
        private const val ACTION_DOZE_PULSE = "com.android.systemui.doze.pulse"
        private const val SYSTEMUI_PACKAGE = "com.android.systemui"
        private const val WAKE_LOCK_TIMEOUT_MS = 1000L
        private const val NANOS_PER_MILLI = 1_000_000L

        // Always-on display also depends on color inversion.
        private val OBSERVED_SETTINGS =
            listOf(
                Settings.Secure.DOZE_PICK_UP_GESTURE,
                Settings.Secure.DOZE_ALWAYS_ON,
                Settings.Secure.ACCESSIBILITY_DISPLAY_INVERSION_ENABLED,
            )
    }
}
