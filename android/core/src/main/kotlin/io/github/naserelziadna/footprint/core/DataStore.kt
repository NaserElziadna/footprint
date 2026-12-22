package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.parseOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/** A downloadable upstream file (site database, README, ...). */
class DataSource(
    val id: String,
    val url: String,
    val fileName: String,
    /** Optional fix-up applied before validating JSON (e.g. DetectDee's invalid escapes). */
    val repair: ((String) -> String)? = null,
)

/** Downloads upstream site databases and caches them on disk. */
open class DataStore(private val dataDir: File, private val settings: () -> Settings) {
    private val cacheDir get() = File(dataDir, "datasets")

    fun fileFor(source: DataSource) = File(cacheDir, source.fileName)

    fun lastUpdated(source: DataSource): Long? = fileFor(source).takeIf(File::exists)?.lastModified()

    /**
     * Returns the file's text, downloading it when missing, stale or [force] is set.
     * If a download fails but an older copy exists, the old copy is used, unless [force] is set.
     */
    suspend fun get(source: DataSource, force: Boolean = false): String = runInterruptible(Dispatchers.IO) {
        val file = fileFor(source)
        val maxAge = TimeUnit.HOURS.toMillis(settings().dataMaxAgeHours.toLong())
        if (!force && file.exists() && System.currentTimeMillis() - file.lastModified() < maxAge) {
            return@runInterruptible file.readText()
        }
        try {
            val text = download(source.url)
            if (source.fileName.endsWith(".json") && parseOrNull(source.repair?.invoke(text) ?: text) == null) {
                throw IOException("the server did not send valid JSON") // never cache a broken file
            }
            cacheDir.mkdirs()
            val tmp = File.createTempFile("dataset", ".tmp", cacheDir)
            tmp.writeText(text)
            if (!tmp.renameTo(file)) throw IOException("could not write ${file.name}")
            text
        } catch (e: InterruptedIOException) {
            // Either a timeout or runInterruptible reacting to a cancellation; the latter must not be swallowed.
            if (Thread.interrupted()) throw InterruptedException()
            fallback(source, force, e)
        } catch (e: IOException) {
            fallback(source, force, e)
        }
    }

    private fun fallback(source: DataSource, force: Boolean, e: IOException): String {
        val file = fileFor(source)
        if (!force && file.exists()) return file.readText()
        throw IOException("Could not download ${source.id}: ${e.message}", e)
    }

    protected open fun download(url: String): String {
        val client = OkHttpClient.Builder()
            .proxyFrom(settings().proxy)
            .callTimeout(90, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        try {
            val request = Request.Builder().url(url)
                .header("User-Agent", "Footprint-Android/0.2 (+https://github.com/NaserElziadna/footprint)")
                .build()
            client.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                return it.body!!.string()
            }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
