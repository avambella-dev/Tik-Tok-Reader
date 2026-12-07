package com.myclivebot

import android.content.Context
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
        val directory = reportsDirectory(context.applicationContext)
        val files = synchronized(lock) {
            directory.listFiles()
                ?.filter { it.isFile && it.extension == "txt" }
                ?.sortedByDescending { it.lastModified() }
                ?.take(MAX_REPORTS)
                .orEmpty()
        }
        if (files.isEmpty()) return "No se han registrado cierres inesperados ni excepciones."
        return files.joinToString("\n\n") { file ->
            runCatching { sanitize(file.readText()) }
                .getOrElse { "No se pudo leer el informe local: ${it.javaClass.simpleName}" }
        }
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
