package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import com.example.diagnostics.AppDiagnostics

/**
 * Installs global uncaught exception handling, captures historical process exit reasons (API 30+),
 * and records memory-pressure callbacks without suppressing exceptions or auto-restarting the app.
 */
class BetManagerApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        AppDiagnostics.init(this)
        AppDiagnostics.recordLifecycleEvent(
            context = this,
            eventName = "Application.onCreate",
            details = "prevTermination=${AppDiagnostics.classifyPreviousTermination(this).name}",
            commitSync = true
        )
    }

    override fun onLowMemory() {
        super.onLowMemory()
        val mem = AppDiagnostics.captureMemorySnapshot(this)
        AppDiagnostics.recordLifecycleEvent(
            context = this,
            eventName = "Application.onLowMemory",
            details = "availMb=${mem.availableMemoryMb} totalMb=${mem.totalMemoryMb} heap=${mem.javaHeapUsedMb}/${mem.javaHeapMaxMb}MB",
            commitSync = true
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            val mem = AppDiagnostics.captureMemorySnapshot(this)
            AppDiagnostics.recordLifecycleEvent(
                context = this,
                eventName = "Application.onTrimMemory",
                details = "level=$level availMb=${mem.availableMemoryMb} heap=${mem.javaHeapUsedMb}/${mem.javaHeapMaxMb}MB",
                commitSync = level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            )
        }
    }
}
