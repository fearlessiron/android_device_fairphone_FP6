/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.fp6.doze

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.util.Log

/** Detects lifts with the wake-up tilt detector. Calls [onTilt] on the thread of [handler]. */
class TiltTrigger(
    context: Context,
    private val handler: Handler,
    private val onTilt: (registrationId: Int, sensorTimestampNs: Long) -> Unit,
) : LiftTrigger {
    private val sensorManager = context.getSystemService(SensorManager::class.java)!!
    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_TILT_DETECTOR, true /* wakeUp */)
    private var listener: SensorEventListener? = null

    override fun register(registrationId: Int): Boolean {
        if (sensor == null) {
            Log.w(TAG, "No wake-up tilt detector, lift to pulse is unavailable")
            return false
        }
        // One listener per registration, so that late events can be told apart.
        val newListener = TiltListener(registrationId)
        val registered =
            sensorManager.registerListener(
                newListener,
                sensor,
                SensorManager.SENSOR_DELAY_NORMAL,
                0 /* maxReportLatencyUs */,
                handler,
            )
        if (registered) {
            listener = newListener
        } else {
            Log.w(TAG, "Failed to register the tilt detector")
        }
        return registered
    }

    override fun unregister() {
        listener?.let { sensorManager.unregisterListener(it) }
        listener = null
    }

    private inner class TiltListener(private val registrationId: Int) : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = onTilt(registrationId, event.timestamp)

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }
}
