package com.glasssuite.xposed.core

/**
 * Runtime debug switches controllable via `adb shell setprop` without root:
 *
 *   adb shell setprop debug.glasssuite.off 1     # disables all hooks on next app launch
 *   adb shell setprop debug.glasssuite.tablet 1  # forces tablet side-rail mode
 *   adb shell setprop debug.glasssuite.trace 1   # enables verbose spring/pill trace logs
 */
internal object Debug {

    private val getProp by lazy {
        runCatching {
            Class.forName("android.os.SystemProperties")
                .getMethod("get", String::class.java, String::class.java)
        }.getOrNull()
    }

    val isOff: Boolean get() = flag("debug.glasssuite.off")
    val forceTablet: Boolean get() = flag("debug.glasssuite.tablet")
    val trace: Boolean by lazy { flag("debug.glasssuite.trace") }

    private fun flag(prop: String): Boolean = runCatching {
        getProp?.invoke(null, prop, "0") == "1"
    }.getOrDefault(false)
}
