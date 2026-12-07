package com.myclivebot

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local-only crash and exception recorder. Diagnostic files remain private to the app.
 */
object DiagnosticsLogger {
    private const val MAX_REPORTS = 10
    private val lock = Any()
    private val sensitiveLine = Regex(
        """(?i)(comment|username|display.?name|avatar|cookie|ttwid|authorization|token|password|secret|webhook|api[_-]?key)"""
    )

    fun install(context: Context) {
        val appContext = context.applicationContext
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current is DiagnosticsUncaughtExceptionHandler) return
        Thread.setDefaultUncaughtExceptionHandler(
            DiagnosticsUncaughtExceptionHandler(appContext, current)
        )
    }

    /** Records an exception that the app handled instead of allowing it to crash. */
    fun recordException(context: Context, source: String, error: Throwable) {
        writeReport(context.applicationContext, "EXCEPCIÓN CONTROLADA", source, Thread.currentThread(), error)
    }

    /** Returns recent local crash/exception reports, newest first, already privacy-filtered. */
    fun readRecentExceptions(context: Context): String {
        val appContext = context.applicationContext
        val directory = reportsDirectory(appContext)
        val files = synchronized(lock) {
            directory.listFiles()
                ?.filter { it.isFile && it.extension == "txt" }
                ?.sortedByDescending { it.lastModified() }
                ?.take(MAX_REPORTS)
                .orEmpty()
        }
        val savedReports = files.joinToString("\n\n") { file ->
            runCatching { sanitize(file.readText()) }
                .getOrElse { "No se pudo leer el informe local: ${it.javaClass.simpleName}" }
        }
        val systemExits = readSystemExitHistory(appContext)
        return listOf(savedReports, systemExits)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .ifBlank { "No se han registrado cierres inesperados ni excepciones." }
    }

    /**
     * Android 11+ keeps a small history of why the process last exited.
     * This also helps identify ANRs and OS/native process termination that
     * cannot be caught by a Kotlin uncaught-exception handler.
     */
    private fun readSystemExitHistory(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return runCatching {
            val activityManager = context.getSystemService(ActivityManager::class.java) ?: return@runCatching ""
            val exits = activityManager.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (exits.isEmpty()) return@runCatching ""
            buildString {
                appendLine("HISTORIAL DE SALIDAS DEL SISTEMA (Android 11+)")
                exits.forEach { exit ->
                    val reason = when (exit.reason) {
                        android.app.ApplicationExitInfo.REASON_ANR -> "ANR — aplicación sin responder"
                        android.app.ApplicationExitInfo.REASON_CRASH -> "Cierre por excepción"
                        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "Cierre nativo"
                        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "Terminación por memoria baja"
                        android.app.ApplicationExitInfo.REASON_SIGNALED -> "Proceso terminado por señal"
                        android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "Salida solicitada por la aplicación"
                        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "Cierre solicitado por el usuario/sistema"
                        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Uso excesivo de recursos"
                        android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "Dependencia del proceso finalizada"
                        android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Error al inicializar el proceso"
                        android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "Cambio de permisos"
                        android.app.ApplicationExitInfo.REASON_FREEZER -> "Proceso finalizado por el sistema"
                        else -> "Otro motivo (código ${exit.reason})"
                    }
                    appendLine("Fecha: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", java.util.Locale.US).format(java.util.Date(exit.timestamp))}")
                    appendLine("Motivo: $reason")
                    appendLine("Proceso: ${exit.processName}")
                    appendLine("Estado: ${exit.status}")
                    appendLine("Descripción: ${exit.description ?: "(sin descripción)"}")
                    appendLine("Memoria PSS/RSS: ${exit.pss} KB / ${exit.rss} KB")
                    appendLine()
                }
            }
        }.getOrElse { "No fue posible consultar el historial de salidas del sistema." }
    }

    private class DiagnosticsUncaughtExceptionHandler(
        private val context: Context,
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            writeReport(context, "CIERRE INESPERADO", "Excepción no controlada", thread, error)
            previous?.uncaughtException(thread, error) ?: run {
                Process.killProcess(Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun writeReport(
        context: Context,
        category: String,
        source: String,
        thread: Thread,
        error: Throwable
    ) {
        runCatching {
            synchronized(lock) {
                val directory = reportsDirectory(context)
                if (!directory.exists()) directory.mkdirs()
                val timestamp = System.currentTimeMillis()
                val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(timestamp))
                val stack = StringWriter().also { writer ->
                    PrintWriter(writer).use { error.printStackTrace(it) }
                }.toString()
                val raw = buildString {
                    appendLine("TIPO: $category")
                    appendLine("FECHA: $date")
                    appendLine("ORIGEN: $source")
                    appendLine("HILO: ${thread.name}")
                    appendLine("EXCEPCIÓN: ${error.javaClass.name}")
                    appendLine("MENSAJE: ${error.message ?: "(sin mensaje)"}")
                    appendLine()
                    appendLine("STACK TRACE")
                    append(stack)
                }
                val file = File(directory, "exception-$timestamp.txt")
                FileOutputStream(file).use { output ->
                    output.write(sanitize(raw).toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                directory.listFiles()
                    ?.filter { it.isFile && it.extension == "txt" }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(MAX_REPORTS)
                    ?.forEach { it.delete() }
            }
        }
    }

    private fun reportsDirectory(context: Context): File =
        File(File(context.filesDir, "diagnostics"), "exceptions")

    private fun sanitize(value: String): String =
        value.lineSequence().joinToString("\n") { line ->
            if (sensitiveLine.containsMatchIn(line)) {
                "[REDACTED — línea con posible dato privado]"
            } else {
                line
            }
        }
}
