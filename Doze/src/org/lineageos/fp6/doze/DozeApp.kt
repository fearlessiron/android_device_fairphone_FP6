/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.fp6.doze

import android.app.Application

/** Persistent, so the system starts it at boot and restarts it after a crash. */
class DozeApp : Application() {
    private lateinit var controller: PulseController

    override fun onCreate() {
        super.onCreate()
        controller = PulseController(this)
        controller.start()
    }
}
