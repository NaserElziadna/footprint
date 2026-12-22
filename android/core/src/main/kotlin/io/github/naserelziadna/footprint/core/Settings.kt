package io.github.naserelziadna.footprint.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@OptIn(ExperimentalSerializationApi::class)
internal val AppJson = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}

@Serializable
data class Settings(
    val timeoutSeconds: Int = 12,
    /** Lower than on the desktop: phones have less memory and slower networks. */
    val concurrency: Int = 24,
    /** Re-download site databases when the cached copy is older than this. */
    val dataMaxAgeHours: Int = 168,
    val proxy: String = "",
    /** Re-check every "found" result with a random username and downgrade catch-all sites. */
    val verifyWithControl: Boolean = true,
    /** Check at most this many sites per engine, most popular first (0 = no limit). */
    val maxSitesPerEngine: Int = 1500,
) {
    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0 Safari/537.36"
    }
}

class SettingsStore(private val dataDir: File) {
    private val file get() = File(dataDir, "settings.json")

    fun load(): Settings = try {
        if (file.exists()) AppJson.decodeFromString(file.readText()) else Settings()
    } catch (_: IOException) {
        Settings()
    } catch (_: SerializationException) {
        Settings()
    }

    fun save(settings: Settings) {
        dataDir.mkdirs()
        file.writeText(AppJson.encodeToString(Settings.serializer(), settings))
    }
}
