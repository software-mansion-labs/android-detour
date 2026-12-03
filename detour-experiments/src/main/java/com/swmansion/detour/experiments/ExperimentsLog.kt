package com.swmansion.detour.experiments

import android.util.Log
import java.util.Collections

// Warnings show in debuggable builds only. Errors always show.
internal class ExperimentsLog(private val debuggable: Boolean) {

    private val warned = Collections.synchronizedSet(HashSet<String>())

    fun warn(message: String) {
        if (debuggable) Log.w(TAG, "$PREFIX $message")
    }

    fun warnOnce(id: String, message: String) {
        if (debuggable && warned.add(id)) Log.w(TAG, "$PREFIX $message")
    }

    fun error(message: String) {
        Log.e(TAG, "$PREFIX $message")
    }

    companion object {
        private const val TAG = "DetourExperiments"
        private const val PREFIX = "[Detour:EXPERIMENTS]"

        val SILENT = ExperimentsLog(debuggable = false)
    }
}
