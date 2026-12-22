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

/** Feeds a [HoldDetector] from the accelerometer and the proximity sensor. */
class HoldSensors(context: Context, private val handler: Handler) : HoldSource {
    private val sensorManager = context.getSystemService(SensorManager::class.java)!!
    private val accelerometer: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val proximity: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY, true /* wakeUp */)
    private var measurement: Measurement? = null

    override fun start(): Boolean {
        stop()
        if (accelerometer == null || proximity == null) {
            Log.w(TAG, "No accelerometer or wake-up proximity sensor, clock is not extended")
            return false
        }
        val new = Measurement(HoldDetector(proximity.maximumRange))
        measurement = new
        if (!register(new.acceleration, accelerometer) || !register(new.proximity, proximity)) {
            Log.w(TAG, "Failed to register the accelerometer or the proximity sensor")
            stop()
            return false
        }
        return true
    }

    override fun stop() {
        measurement?.let {
            sensorManager.unregisterListener(it.acceleration)
            sensorManager.unregisterListener(it.proximity)
        }
        measurement = null
    }

    override fun evaluate(nowMs: Long): HoldResult =
        measurement?.detector?.evaluate(nowMs) ?: HoldResult(false, false, "not measuring")

    private fun register(listener: SensorEventListener, sensor: Sensor): Boolean =
        sensorManager.registerListener(
            listener,
            sensor,
            SAMPLING_PERIOD_US,
            0 /* maxReportLatencyUs */,
            handler,
        )

    /** The listeners keep their own detector, so late events cannot reach the next measurement. */
    private class Measurement(val detector: HoldDetector) {
        val acceleration = AccelerationListener(detector)
        val proximity = ProximityListener(detector)
    }

    private class AccelerationListener(private val detector: HoldDetector) : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) =
            detector.onAcceleration(
                event.timestamp,
                event.values[0],
                event.values[1],
                event.values[2],
            )

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }

    private class ProximityListener(private val detector: HoldDetector) : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = detector.onProximity(event.values[0])

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }

    companion object {
        private const val SAMPLING_PERIOD_US = 20_000
    }
}
