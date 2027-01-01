package com.example.diagnostics

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class TerminationClassification {
    CRASH,
    ANR,
    PROCESS_TERMINATION,
    INTENTIONAL_EXIT,
    NORMAL_OR_UNKNOWN
}

data class CrashReport(
    val timestampMs: Long,
    val isoTimestamp: String,
    val source: String,
    val exceptionType: String,
    val message: String,
    val stackTrace: String,
    val threadName: String,
    val lastLifecycleEvent: String,
    val activeScreen: String,
    val intentionalExit: Boolean,
    val accessibilityConnected: Boolean,
    val processRecreated: Boolean,
    val availableMemoryMb: Long,
    val totalMemoryMb: Long,
    val lowMemory: Boolean,
    val javaHeapUsedMb: Long,
    val javaHeapMaxMb: Long,
    val backgroundServiceState: String,
    val exitRequestSource: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("timestampMs", timestampMs)
        put("isoTimestamp", isoTimestamp)
        put("source", source)
        put("exceptionType", exceptionType)
        put("message", message)
        put("stackTrace", stackTrace)
        put("threadName", threadName)
        put("lastLifecycleEvent", lastLifecycleEvent)
        put("activeScreen", activeScreen)
        put("intentionalExit", intentionalExit)
        put("accessibilityConnected", accessibilityConnected)
        put("processRecreated", processRecreated)
        put("availableMemoryMb", availableMemoryMb)
        put("totalMemoryMb", totalMemoryMb)
        put("lowMemory", lowMemory)
        put("javaHeapUsedMb", javaHeapUsedMb)
        put("javaHeapMaxMb", javaHeapMaxMb)
        put("backgroundServiceState", backgroundServiceState)
        put("exitRequestSource", exitRequestSource)
    }

    val isFatal: Boolean
        get() = AppDiagnostics.isFatalCrashSource(source)

    companion object {
        fun fromJson(raw: String?): CrashReport? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val o = JSONObject(raw)
                CrashReport(
                    timestampMs = o.optLong("timestampMs", 0L),
                    isoTimestamp = o.optString("isoTimestamp", ""),
                    source = o.optString("source", ""),
                    exceptionType = o.optString("exceptionType", ""),
                    message = o.optString("message", ""),
                    stackTrace = o.optString("stackTrace", ""),
                    threadName = o.optString("threadName", ""),
                    lastLifecycleEvent = o.optString("lastLifecycleEvent", ""),
                    activeScreen = o.optString("activeScreen", ""),
                    intentionalExit = o.optBoolean("intentionalExit", false),
                    accessibilityConnected = o.optBoolean("accessibilityConnected", false),
                    processRecreated = o.optBoolean("processRecreated", false),
                    availableMemoryMb = o.optLong("availableMemoryMb", -1L),
                    totalMemoryMb = o.optLong("totalMemoryMb", -1L),
                    lowMemory = o.optBoolean("lowMemory", false),
                    javaHeapUsedMb = o.optLong("javaHeapUsedMb", -1L),
                    javaHeapMaxMb = o.optLong("javaHeapMaxMb", -1L),
                    backgroundServiceState = o.optString("backgroundServiceState", ""),
                    exitRequestSource = o.optString("exitRequestSource", "")
                )
            }.getOrNull()
        }
    }
}

data class ProcessExitSummary(
    val timestampMs: Long,
    val reasonCode: Int,
    val reasonName: String,
    val status: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val description: String,
    val classification: TerminationClassification
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("timestampMs", timestampMs)
        put("reasonCode", reasonCode)
        put("reasonName", reasonName)
        put("status", status)
        put("importance", importance)
        put("pssKb", pssKb)
        put("rssKb", rssKb)
        put("description", description)
        put("classification", classification.name)
    }

    companion object {
        fun fromJson(raw: String?): ProcessExitSummary? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val o = JSONObject(raw)
                val cls = runCatching {
                    TerminationClassification.valueOf(o.optString("classification", TerminationClassification.NORMAL_OR_UNKNOWN.name))
                }.getOrDefault(TerminationClassification.NORMAL_OR_UNKNOWN)
                ProcessExitSummary(
                    timestampMs = o.optLong("timestampMs", 0L),
                    reasonCode = o.optInt("reasonCode", -1),
                    reasonName = o.optString("reasonName", "UNKNOWN"),
                    status = o.optInt("status", 0),
                    importance = o.optInt("importance", 0),
                    pssKb = o.optLong("pssKb", 0L),
                    rssKb = o.optLong("rssKb", 0L),
                    description = o.optString("description", ""),
                    classification = cls
                )
            }.getOrNull()
        }
    }
}

data class MemorySnapshot(
    val availableMemoryMb: Long,
    val totalMemoryMb: Long,
    val lowMemory: Boolean,
    val javaHeapUsedMb: Long,
    val javaHeapMaxMb: Long
)

/**
 * Persistent crash, process-exit, memory, and lifecycle diagnostic store.
 * Writes synchronously with SharedPreferences.commit() on fatal/critical paths so diagnostics
 * survive immediate process death. Never swallows or suppresses uncaught exceptions.
 */
object AppDiagnostics {
    private const val TAG = "AppDiagnostics"
    private const val PREFS_NAME = "betmanager_diagnostics"
    private const val KEY_LAST_CRASH = "last_crash_report"
    private const val KEY_LAST_FATAL_CRASH = "last_fatal_crash_report"
    private const val KEY_CRASH_HISTORY = "crash_history"
    private const val KEY_EXIT_REQUEST_SOURCE = "exit_request_source"
    private const val KEY_LAST_PROCESS_EXIT = "last_process_exit_summary"
    private const val KEY_LAST_SEEN_EXIT_TS = "last_seen_process_exit_ts"
    private const val KEY_LIFECYCLE_BREADCRUMBS = "lifecycle_breadcrumbs"
    private const val KEY_LAST_LIFECYCLE_EVENT = "last_lifecycle_event"
    private const val KEY_ACTIVE_SCREEN = "active_screen"
    private const val KEY_INTENTIONAL_EXIT = "intentional_exit"
    private const val KEY_ACCESSIBILITY_CONNECTED = "accessibility_connected"
    private const val KEY_PROCESS_RECREATED = "process_recreated"
    private const val KEY_BACKGROUND_SERVICE_STATE = "background_service_state"
    private const val MAX_BREADCRUMBS = 30
    private const val MAX_CRASH_HISTORY = 5
    private const val MAX_STACK_TRACE_CHARS = 12_000

    const val SOURCE_UNCAUGHT_EXCEPTION = "UNCAUGHT_EXCEPTION"
    private const val SOURCE_COROUTINE_PREFIX = "COROUTINE_EXCEPTION"
    private const val SOURCE_NON_FATAL_PREFIX = "NON_FATAL"

    private val lock = Any()
    private val breadcrumbs = CopyOnWriteArrayList<String>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var handlerInstalled: Boolean = false

    @Volatile
    private var lastLifecycleEvent: String = "NONE"

    @Volatile
    private var activeScreen: String = "UNKNOWN"

    @Volatile
    private var intentionalExit: Boolean = false

    @Volatile
    private var accessibilityConnected: Boolean = false

    @Volatile
    private var processRecreated: Boolean = false

    @Volatile
    private var backgroundServiceState: String = "STOPPED"

    @Volatile
    private var lastExitRequestSource: String = ""

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        installUncaughtExceptionHandler(ctx)
        captureHistoricalExitReasons(ctx)
    }

    fun installUncaughtExceptionHandler(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        synchronized(lock) {
            if (handlerInstalled) return
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    persistCrashReport(
                        context = ctx,
                        source = SOURCE_UNCAUGHT_EXCEPTION,
                        threadName = thread.name,
                        throwable = throwable
                    )
                } catch (diagError: Throwable) {
                    Log.e(TAG, "Failed to persist crash report", diagError)
                }
                // Always delegate to previous handler so Android crash reporting/termination proceeds honestly.
                previous?.uncaughtException(thread, throwable)
            }
            handlerInstalled = true
        }
    }

    fun setActiveScreen(screen: String, context: Context? = null) {
        activeScreen = screen.ifBlank { "UNKNOWN" }
        (context?.applicationContext ?: appContext)?.let { ctx ->
            runCatching {
                prefs(ctx).edit().putString(KEY_ACTIVE_SCREEN, activeScreen).apply()
            }
        }
    }

    fun setIntentionalExit(context: Context?, exiting: Boolean) {
        intentionalExit = exiting
        (context?.applicationContext ?: appContext)?.let { ctx ->
            runCatching {
                prefs(ctx).edit().putBoolean(KEY_INTENTIONAL_EXIT, exiting).commit()
            }
        }
    }

    /** Records which user-visible action requested an intentional exit, for post-mortem attribution. */
    fun setExitRequestSource(context: Context?, source: String) {
        lastExitRequestSource = source
        val ctx = context?.applicationContext ?: appContext ?: return
        runCatching {
            prefs(ctx).edit().putString(KEY_EXIT_REQUEST_SOURCE, source).commit()
        }
    }

    fun getLastExitRequestSource(context: Context): String =
        prefs(context).getString(KEY_EXIT_REQUEST_SOURCE, "").orEmpty()

    fun isFatalCrashSource(source: String): Boolean =
        source == SOURCE_UNCAUGHT_EXCEPTION || source.startsWith(SOURCE_COROUTINE_PREFIX)

    fun setAccessibilityConnected(context: Context?, connected: Boolean) {
        accessibilityConnected = connected
        backgroundServiceState = if (connected) "ACCESSIBILITY_CONNECTED" else "ACCESSIBILITY_DISCONNECTED"
        (context?.applicationContext ?: appContext)?.let { ctx ->
            runCatching {
                prefs(ctx).edit()
                    .putBoolean(KEY_ACCESSIBILITY_CONNECTED, connected)
                    .putString(KEY_BACKGROUND_SERVICE_STATE, backgroundServiceState)
                    .apply()
            }
        }
    }

    fun setBackgroundServiceState(context: Context?, state: String) {
        backgroundServiceState = state.ifBlank { "UNKNOWN" }
        (context?.applicationContext ?: appContext)?.let { ctx ->
            runCatching {
                prefs(ctx).edit().putString(KEY_BACKGROUND_SERVICE_STATE, backgroundServiceState).apply()
            }
        }
    }

    fun setProcessRecreated(context: Context?, recreated: Boolean) {
        processRecreated = recreated
        (context?.applicationContext ?: appContext)?.let { ctx ->
            runCatching {
                prefs(ctx).edit().putBoolean(KEY_PROCESS_RECREATED, recreated).apply()
            }
        }
    }

    fun recordLifecycleEvent(
        context: Context?,
        eventName: String,
        details: String = "",
        commitSync: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val entry = "${formatIso(now)} | $eventName" + if (details.isNotBlank()) " | $details" else ""
        lastLifecycleEvent = if (details.isNotBlank()) "$eventName ($details)" else eventName
        synchronized(lock) {
            breadcrumbs.add(entry)
            while (breadcrumbs.size > MAX_BREADCRUMBS) {
                breadcrumbs.removeAt(0)
            }
        }
        val ctx = context?.applicationContext ?: appContext ?: return
        runCatching {
            val arr = JSONArray()
            synchronized(lock) {
                breadcrumbs.forEach { arr.put(it) }
            }
            val editor = prefs(ctx).edit()
                .putString(KEY_LAST_LIFECYCLE_EVENT, lastLifecycleEvent)
                .putString(KEY_ACTIVE_SCREEN, activeScreen)
                .putBoolean(KEY_INTENTIONAL_EXIT, intentionalExit)
                .putBoolean(KEY_ACCESSIBILITY_CONNECTED, accessibilityConnected)
                .putBoolean(KEY_PROCESS_RECREATED, processRecreated)
                .putString(KEY_BACKGROUND_SERVICE_STATE, backgroundServiceState)
                .putString(KEY_LIFECYCLE_BREADCRUMBS, arr.toString())
            if (commitSync) editor.commit() else editor.apply()
        }
    }

    fun recordCoroutineException(context: Context?, source: String, throwable: Throwable) {
        Log.e(TAG, "Uncaught coroutine exception in $source", throwable)
        val ctx = context?.applicationContext ?: appContext ?: return
        runCatching {
            persistCrashReport(
                context = ctx,
                source = "$SOURCE_COROUTINE_PREFIX:$source",
                threadName = Thread.currentThread().name,
                throwable = throwable
            )
        }
    }

    fun recordNonFatalCrash(context: Context?, source: String, throwable: Throwable) {
        Log.e(TAG, "Captured unexpected failure in $source", throwable)
        val ctx = context?.applicationContext ?: appContext ?: return
        runCatching {
            persistCrashReport(
                context = ctx,
                source = "$SOURCE_NON_FATAL_PREFIX:$source",
                threadName = Thread.currentThread().name,
                throwable = throwable
            )
        }
    }

    fun persistCrashReport(
        context: Context,
        source: String,
        threadName: String,
        throwable: Throwable
    ): CrashReport {
        val ctx = context.applicationContext
        val now = System.currentTimeMillis()
        val mem = captureMemorySnapshot(ctx)
        val stack = formatStackTrace(throwable)
        val report = CrashReport(
            timestampMs = now,
            isoTimestamp = formatIso(now),
            source = source,
            exceptionType = throwable.javaClass.name,
            message = throwable.message.orEmpty(),
            stackTrace = stack,
            threadName = threadName,
            lastLifecycleEvent = lastLifecycleEvent,
            activeScreen = activeScreen,
            intentionalExit = intentionalExit,
            accessibilityConnected = accessibilityConnected,
            processRecreated = processRecreated,
            availableMemoryMb = mem.availableMemoryMb,
            totalMemoryMb = mem.totalMemoryMb,
            lowMemory = mem.lowMemory,
            javaHeapUsedMb = mem.javaHeapUsedMb,
            javaHeapMaxMb = mem.javaHeapMaxMb,
            backgroundServiceState = backgroundServiceState,
            exitRequestSource = lastExitRequestSource.ifBlank {
                runCatching { getLastExitRequestSource(ctx) }.getOrDefault("")
            }
        )
        val json = report.toJson().toString()
        val editor = prefs(ctx).edit().putString(KEY_LAST_CRASH, json)
        // A non-fatal record must never overwrite the fatal evidence used to classify the previous death.
        if (report.isFatal) {
            editor.putString(KEY_LAST_FATAL_CRASH, json)
        }
        editor.commit()
        appendCrashHistory(ctx, report)
        recordLifecycleEvent(
            context = ctx,
            eventName = "CRASH_RECORDED:$source",
            details = "${report.exceptionType}: ${report.message.take(120)}",
            commitSync = true
        )
        return report
    }

    private fun appendCrashHistory(context: Context, report: CrashReport) {
        runCatching {
            val existing = getCrashHistory(context).toMutableList()
            existing.add(0, report)
            while (existing.size > MAX_CRASH_HISTORY) {
                existing.removeAt(existing.lastIndex)
            }
            val arr = JSONArray()
            existing.forEach { arr.put(it.toJson()) }
            prefs(context).edit().putString(KEY_CRASH_HISTORY, arr.toString()).commit()
        }
    }

    /** Most recent fatal (uncaught / uncaught-coroutine) crash. Non-fatal records never appear here. */
    fun getLastFatalCrashReport(context: Context): CrashReport? =
        CrashReport.fromJson(prefs(context).getString(KEY_LAST_FATAL_CRASH, null))
            ?.takeIf { it.isFatal }
            ?: getLastCrashReport(context)?.takeIf { it.isFatal }

    /** Up to [MAX_CRASH_HISTORY] most recent crash/failure records, newest first. */
    fun getCrashHistory(context: Context): List<CrashReport> {
        val raw = prefs(context).getString(KEY_CRASH_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    CrashReport.fromJson(arr.optJSONObject(i)?.toString())?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun captureMemorySnapshot(context: Context): MemorySnapshot {
        val runtime = Runtime.getRuntime()
        val javaUsedMb = ((runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
        val javaMaxMb = (runtime.maxMemory() / (1024L * 1024L)).coerceAtLeast(0L)
        var availMb = -1L
        var totalMb = -1L
        var lowMem = false
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                availMb = info.availMem / (1024L * 1024L)
                totalMb = info.totalMem / (1024L * 1024L)
                lowMem = info.lowMemory
            }
        }
        return MemorySnapshot(
            availableMemoryMb = availMb,
            totalMemoryMb = totalMb,
            lowMemory = lowMem,
            javaHeapUsedMb = javaUsedMb,
            javaHeapMaxMb = javaMaxMb
        )
    }

    fun captureHistoricalExitReasons(context: Context): ProcessExitSummary? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val latest = exits.firstOrNull() ?: return null
            val lastSeen = prefs(context).getLong(KEY_LAST_SEEN_EXIT_TS, 0L)
            if (latest.timestamp <= lastSeen) {
                return getLastProcessExitSummary(context)
            }
            val reasonName = exitReasonName(latest.reason)
            val wasIntentional = prefs(context).getBoolean(KEY_INTENTIONAL_EXIT, false)
            val classification = classifyExitReason(
                reasonCode = latest.reason,
                wasIntentionalExit = wasIntentional,
                hasMatchingCrashReport = getLastFatalCrashReport(context)?.timestampMs?.let {
                    kotlin.math.abs(latest.timestamp - it) <= 15_000L
                } ?: false
            )
            val summary = ProcessExitSummary(
                timestampMs = latest.timestamp,
                reasonCode = latest.reason,
                reasonName = reasonName,
                status = latest.status,
                importance = latest.importance,
                pssKb = latest.pss,
                rssKb = latest.rss,
                description = latest.description.orEmpty(),
                classification = classification
            )
            prefs(context).edit()
                .putLong(KEY_LAST_SEEN_EXIT_TS, latest.timestamp)
                .putString(KEY_LAST_PROCESS_EXIT, summary.toJson().toString())
                .commit()
            summary
        }.getOrNull()
    }

    fun classifyExitReason(
        reasonCode: Int,
        wasIntentionalExit: Boolean,
        hasMatchingCrashReport: Boolean
    ): TerminationClassification {
        if (hasMatchingCrashReport) return TerminationClassification.CRASH
        return when (reasonCode) {
            REASON_CRASH,
            REASON_CRASH_NATIVE,
            REASON_INITIALIZATION_FAILURE -> TerminationClassification.CRASH
            REASON_ANR -> TerminationClassification.ANR
            REASON_LOW_MEMORY,
            REASON_SIGNALED,
            REASON_EXCESSIVE_RESOURCE_USAGE,
            REASON_FREEZER,
            REASON_DEPENDENCY_DIED -> TerminationClassification.PROCESS_TERMINATION
            REASON_EXIT_SELF -> if (wasIntentionalExit) TerminationClassification.INTENTIONAL_EXIT else TerminationClassification.PROCESS_TERMINATION
            REASON_USER_REQUESTED,
            REASON_USER_STOPPED -> if (wasIntentionalExit) TerminationClassification.INTENTIONAL_EXIT else TerminationClassification.PROCESS_TERMINATION
            else -> if (wasIntentionalExit) TerminationClassification.INTENTIONAL_EXIT else TerminationClassification.NORMAL_OR_UNKNOWN
        }
    }

    fun classifyPreviousTermination(context: Context): TerminationClassification {
        val lastCrash = getLastFatalCrashReport(context)
        val lastExit = getLastProcessExitSummary(context)
        if (lastExit != null) {
            val fromSystem = lastExit.classification
            // A recorded fatal crash beats an unattributed "normal" system exit reason.
            if (fromSystem == TerminationClassification.NORMAL_OR_UNKNOWN && lastCrash != null) {
                return TerminationClassification.CRASH
            }
            return fromSystem
        }
        if (lastCrash != null) return TerminationClassification.CRASH
        val wasIntentional = prefs(context).getBoolean(KEY_INTENTIONAL_EXIT, false)
        return if (wasIntentional) TerminationClassification.INTENTIONAL_EXIT else TerminationClassification.NORMAL_OR_UNKNOWN
    }

    fun getLastCrashReport(context: Context): CrashReport? =
        CrashReport.fromJson(prefs(context).getString(KEY_LAST_CRASH, null))

    fun getLastProcessExitSummary(context: Context): ProcessExitSummary? =
        ProcessExitSummary.fromJson(prefs(context).getString(KEY_LAST_PROCESS_EXIT, null))

    fun getLifecycleBreadcrumbs(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_LIFECYCLE_BREADCRUMBS, null) ?: return breadcrumbs.toList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    add(arr.optString(i))
                }
            }
        }.getOrDefault(breadcrumbs.toList())
    }

    fun clearDiagnostics(context: Context) {
        synchronized(lock) {
            breadcrumbs.clear()
            lastLifecycleEvent = "NONE"
            activeScreen = "UNKNOWN"
            intentionalExit = false
            processRecreated = false
            lastExitRequestSource = ""
        }
        prefs(context).edit().clear().commit()
    }

    fun exitReasonName(reasonCode: Int): String = when (reasonCode) {
        REASON_EXIT_SELF -> "EXIT_SELF"
        REASON_SIGNALED -> "SIGNALED"
        REASON_LOW_MEMORY -> "LOW_MEMORY"
        REASON_CRASH -> "CRASH"
        REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        REASON_ANR -> "ANR"
        REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        REASON_USER_REQUESTED -> "USER_REQUESTED"
        REASON_USER_STOPPED -> "USER_STOPPED"
        REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        REASON_OTHER -> "OTHER"
        REASON_FREEZER -> "FREEZER"
        else -> "UNKNOWN($reasonCode)"
    }

    private fun formatStackTrace(throwable: Throwable): String {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        throwable.printStackTrace(pw)
        pw.flush()
        val full = sw.toString()
        return if (full.length > MAX_STACK_TRACE_CHARS) full.take(MAX_STACK_TRACE_CHARS) + "\n...[truncated]" else full
    }

    private fun formatIso(timeMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date(timeMs))

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Constant mirrors of ApplicationExitInfo.REASON_* so unit tests work across SDK levels.
    const val REASON_EXIT_SELF = 1
    const val REASON_SIGNALED = 2
    const val REASON_LOW_MEMORY = 3
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6
    const val REASON_INITIALIZATION_FAILURE = 7
    const val REASON_PERMISSION_CHANGE = 8
    const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
    const val REASON_USER_REQUESTED = 10
    const val REASON_USER_STOPPED = 11
    const val REASON_DEPENDENCY_DIED = 12
    const val REASON_OTHER = 13
    const val REASON_FREEZER = 14
}
