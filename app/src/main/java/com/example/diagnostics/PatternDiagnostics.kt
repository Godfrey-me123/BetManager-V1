package com.example.diagnostics

import android.util.Log

enum class PatternDiagnosticSeverity { INFO, WARNING, ERROR }

data class PatternDiagnosticEntry(
    val component: String,
    val operation: String,
    val severity: PatternDiagnosticSeverity,
    val message: String,
    val timestampMs: Long
)

/**
 * Diagnostic sink for strategy configuration and pattern recognition.
 * Every entry carries the responsible component and operation so a failure can be traced
 * without dumping user data (only ids, names and counts are ever recorded).
 */
object PatternDiagnostics {

    private const val TAG = "PatternDiag"
    private const val MAX_ENTRIES = 200

    private val lock = Any()
    private val entries = ArrayDeque<PatternDiagnosticEntry>()

    fun info(component: String, operation: String, message: String) =
        record(component, operation, PatternDiagnosticSeverity.INFO, message)

    fun warn(component: String, operation: String, message: String) =
        record(component, operation, PatternDiagnosticSeverity.WARNING, message)

    fun error(component: String, operation: String, message: String) =
        record(component, operation, PatternDiagnosticSeverity.ERROR, message)

    fun record(
        component: String,
        operation: String,
        severity: PatternDiagnosticSeverity,
        message: String
    ) {
        val entry = PatternDiagnosticEntry(
            component = component,
            operation = operation,
            severity = severity,
            message = message,
            timestampMs = System.currentTimeMillis()
        )
        synchronized(lock) {
            entries.addLast(entry)
            while (entries.size > MAX_ENTRIES) {
                entries.removeFirst()
            }
        }
        val priority = when (severity) {
            PatternDiagnosticSeverity.INFO -> Log.INFO
            PatternDiagnosticSeverity.WARNING -> Log.WARN
            PatternDiagnosticSeverity.ERROR -> Log.ERROR
        }
        // android.jar stubs throw in plain JVM unit tests; logging must never mask the caller's outcome.
        runCatching { Log.println(priority, TAG, "[$component] $operation: $message") }
    }

    fun entries(): List<PatternDiagnosticEntry> = synchronized(lock) { entries.toList() }

    fun entriesFor(component: String, operation: String? = null): List<PatternDiagnosticEntry> =
        entries().filter { it.component == component && (operation == null || it.operation == operation) }

    fun clear() = synchronized(lock) { entries.clear() }
}
