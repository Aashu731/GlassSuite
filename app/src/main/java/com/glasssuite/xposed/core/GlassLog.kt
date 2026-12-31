package com.glasssuite.xposed.core

import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Centralized logger under tag `GlassSuite` (`adb logcat -s GlassSuite`),
 * with optional forwarding to the Xposed framework log.
 */
internal object GlassLog {
    const val TAG = "GlassSuite"

    @Volatile
    private var xposedSink: ((Int, String, String, Throwable?) -> Unit)? = null

    private val loggedOnce = ConcurrentHashMap.newKeySet<String>()

    fun bindXposedSink(sink: (priority: Int, tag: String, msg: String, tr: Throwable?) -> Unit) {
        xposedSink = sink
    }

    fun i(msg: String) {
        runCatching { Log.i(TAG, msg) }
        runCatching { xposedSink?.invoke(Log.INFO, TAG, msg, null) }
    }

    fun w(msg: String, t: Throwable? = null) {
        runCatching { Log.w(TAG, msg, t) }
        runCatching { xposedSink?.invoke(Log.WARN, TAG, msg, t) }
    }

    /** Logs a warning at most once per process for fail-safe step-aside diagnostics. */
    fun wOnce(key: String, msg: String, t: Throwable? = null) {
        if (loggedOnce.add(key)) {
            w(msg, t)
        }
    }

    fun trace(msg: String) {
        if (Debug.trace) {
            runCatching { Log.d(TAG, msg) }
        }
    }
}

/**
 * Crash-isolation wrapper: runs [block] inside [runCatching] and logs any
 * failure to `GlassSuite` so no module error ever propagates into a host app.
 */
internal inline fun safe(what: String, block: () -> Unit) {
    runCatching(block).onFailure { t ->
        GlassLog.w("failed: $what", t)
    }
}
