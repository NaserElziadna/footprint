package io.github.naserelziadna.footprint

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import io.github.naserelziadna.footprint.core.Settings
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Writes what the app does to a file the user can share when something goes wrong.
 * The log stays on the device until then. Searched usernames are masked (see [mask]).
 */
object AppLog {
    private const val TAG = "Footprint"
    private const val MAX_BYTES = 2L * 1024 * 1024
    private val time = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "log").apply { isDaemon = true } }

    private lateinit var dir: File
    private val current get() = File(dir, "footprint.log")
    private val previous get() = File(dir, "footprint.1.log")
    private val crashMark get() = File(dir, "crashed")

    @Volatile private var secret: Regex? = null

    /** True when the previous run ended in a crash that the user has not been told about yet. */
    @Volatile var crashedLastTime = false
        private set

    fun start(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
        crashedLastTime = crashMark.delete()
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Written directly: the process is about to end, so nothing may be left in the queue.
            try {
                writer.shutdown()
                writer.awaitTermination(1, TimeUnit.SECONDS)
                append(line("E", "CRASH on thread ${thread.name}\n${error.stackTraceToString()}"))
                crashMark.createNewFile()
            } catch (_: Throwable) {
                // Never get in the way of the system's own crash handling.
            }
            next?.uncaughtException(thread, error)
        }
        i("---- app started: ${describe(context)}")
    }

    /** Replaces [username] with `<user>` in everything logged from now on. */
    fun mask(names: List<String>) {
        secret = Regex(names.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
    }

    fun i(message: String) = write("I", message)

    fun w(message: String, error: Throwable? = null) = write("W", if (error == null) message else "$message\n${error.stackTraceToString()}")

    private fun write(level: String, message: String) {
        val text = line(level, message)
        if (level == "W") Log.w(TAG, text) else Log.i(TAG, text)
        try {
            writer.execute { append(text) }
        } catch (_: RejectedExecutionException) {
            // The app is crashing.
        }
    }

    private fun line(level: String, message: String): String {
        val masked = secret?.replace(message, "<user>") ?: message
        return "${time.format(Instant.now())} $level $masked\n"
    }

    private fun append(text: String) {
        try {
            if (current.length() > MAX_BYTES) {
                previous.delete()
                current.renameTo(previous)
            }
            current.appendText(text)
        } catch (_: IOException) {
            // Storage is full; there is nowhere to report that.
        }
    }

    fun crashSeen() {
        crashedLastTime = false
    }

    fun clear() = writer.execute {
        previous.delete()
        current.delete()
    }

    /** Builds one text file with device facts, how earlier runs ended, the log and Android's own messages. Slow. */
    fun report(context: Context, settings: Settings): File {
        writer.submit {}.get(5, TimeUnit.SECONDS) // everything logged so far is on disk
        val file = File(File(context.cacheDir, "shared").apply { mkdirs() }, "footprint-log.txt")
        file.bufferedWriter().use { out ->
            out.appendLine("Footprint log, ${Instant.now()}")
            out.appendLine(describe(context))
            out.appendLine("Settings: ${describe(settings)}")
            exits(context).forEach(out::appendLine)
            for (part in listOf(previous, current)) if (part.exists()) {
                out.appendLine("==== ${part.name}")
                part.bufferedReader().use { it.copyTo(out) }
            }
            out.appendLine("==== logcat (this app only)")
            out.append(line("I", logcat()))
        }
        return file
    }

    fun describe(s: Settings) = "timeout=${s.timeoutSeconds}s parallel=${s.concurrency} maxSites=${s.maxSitesPerEngine} " +
        "maxAge=${s.dataMaxAgeHours}h verify=${s.verifyWithControl} proxy=${if (s.proxy.isEmpty()) "none" else s.proxy.substringBefore("://")}"

    private fun describe(context: Context): String {
        val memory = context.getSystemService(ActivityManager::class.java)
        return "Footprint ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE}) on ${Build.MANUFACTURER} ${Build.MODEL}, " +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.firstOrNull()}, heap limit ${memory.largeMemoryClass} MB"
    }

    /** Android 11+ remembers why earlier runs ended, including freezes and out-of-memory kills. */
    private fun exits(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return try {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 5).map {
                "Earlier exit at ${Instant.ofEpochMilli(it.timestamp)}: reason=${it.reason} status=${it.status} memory=${it.pss / 1024} MB ${it.description.orEmpty()}"
            }
        } catch (e: RuntimeException) {
            listOf("Earlier exits not available: $e")
        }
    }

    private fun logcat(): String = try {
        val process = ProcessBuilder("logcat", "-d", "-t", "800").redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { it.readText() }
    } catch (e: IOException) {
        "not available: $e"
    }
}
