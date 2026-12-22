/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.fp6.doze

/** Reports that the device was lifted. Implementations are interchangeable. */
interface LiftTrigger {
    /**
     * Starts reporting lifts, tagged with [registrationId].
     *
     * @return false if the sensor is missing or the registration was refused
     */
    fun register(registrationId: Int): Boolean

    fun unregister()
}
