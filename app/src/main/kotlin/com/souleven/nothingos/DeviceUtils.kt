package com.souleven.nothingos

import android.os.Build

object DeviceUtils {

    private val PHONE2_MODELS = setOf("A065", "AIN065")
    private const val PHONE2_DEVICE = "Pong"

    /**
     * Nothing Phone (2) is sold as A065 (global) / AIN065 (India) and uses the
     * "Pong" device codename. Checking both keeps the gate stable across
     * regional variants and OS builds.
     */
    fun isPhone2(): Boolean =
        Build.DEVICE.equals(PHONE2_DEVICE, ignoreCase = true) ||
            Build.MODEL in PHONE2_MODELS

    fun describe(): String = "model=${Build.MODEL}, device=${Build.DEVICE}"
}
