package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Face recognition services that find social media profiles matching a face. */
enum class FaceSearchEngine(
    val title: String,
    val description: String,
) {
    PimEyes("PimEyes", "Find profiles and pages with similar faces across the web"),
    FaceCheck("FaceCheck.id", "Reverse face search across social media and websites"),
    BetaFace("BetaFace", "Find similar faces in public databases"),
}

data class FaceMatch(
    val engine: FaceSearchEngine,
    val url: String,
    val title: String,
    val thumbnail: String? = null,
    val profile: String? = null,
    val similarity: Int = 0,
    val platform: String = "",
) {
    val site: String get() = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: url
}

class FaceFindings(val matches: List<FaceMatch>, val error: String? = null)

/** A client for face recognition services. */
class FaceRecognizer(settings: Settings) : AutoCloseable {
    private val client = OkHttpClient.Builder().proxyFrom(settings.proxy)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    suspend fun search(engine: FaceSearchEngine, jpeg: ByteArray): FaceFindings = when (engine) {
        FaceSearchEngine.PimEyes -> searchPimEyes(jpeg)
        FaceSearchEngine.FaceCheck -> searchFaceCheck(jpeg)
        FaceSearchEngine.BetaFace -> searchBetaFace(jpeg)
    }

    private suspend fun searchPimEyes(jpeg: ByteArray): FaceFindings {
        return try {
            // PimEyes web interface - would need API key for production
            val html = send(FaceSearchEngine.PimEyes, "https://pimeyes.com/", jpeg)
            FaceParsers.pimEyes(html)
        } catch (e: Exception) {
            FaceFindings(emptyList(), "${FaceSearchEngine.PimEyes.title}: ${e.message}")
        }
    }

    private suspend fun searchFaceCheck(jpeg: ByteArray): FaceFindings {
        return try {
            // FaceCheck.id search
            val html = send(FaceSearchEngine.FaceCheck, "https://facecheck.id/api/search", jpeg)
            FaceParsers.faceCheck(html)
        } catch (e: Exception) {
            FaceFindings(emptyList(), "${FaceSearchEngine.FaceCheck.title}: ${e.message}")
        }
    }

    private suspend fun searchBetaFace(jpeg: ByteArray): FaceFindings {
        return try {
            // BetaFace API
            val html = send(FaceSearchEngine.BetaFace, "https://www.betaface.com/api/v2/search", jpeg)
            FaceParsers.betaFace(html)
        } catch (e: Exception) {
            FaceFindings(emptyList(), "${FaceSearchEngine.BetaFace.title}: ${e.message}")
        }
    }

    private suspend fun send(engine: FaceSearchEngine, url: String, jpeg: ByteArray): String = runInterruptible(Dispatchers.IO) {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("image", "photo.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()

        client.newCall(
            Request.Builder()
                .url(url)
                .post(form)
                .header("User-Agent", Settings.USER_AGENT)
                .build()
        ).execute().use { response ->
            if (!response.isSuccessful) throw IOException("${engine.title} answered HTTP ${response.code}")
            response.body!!.string()
        }
    }

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }
}

/** Parse face recognition responses from various services. */
object FaceParsers {
    private val tag = Regex("<[^>]+>")
    private val href = Regex("""<a\s[^>]*?href=["']([^"']+)["']""")

    fun pimEyes(html: String): FaceFindings {
        // Parse PimEyes results
        return try {
            val matches = href.findAll(html)
                .mapNotNull { match ->
                    val url = match.groupValues[1]
                    if (!isValidProfileUrl(url)) return@mapNotNull null
                    FaceMatch(
                        engine = FaceSearchEngine.PimEyes,
                        url = url,
                        title = extractDomain(url),
                        platform = extractPlatform(url),
                        similarity = 85 // Placeholder
                    )
                }
                .distinctBy { it.url }
                .take(50)
            FaceFindings(matches)
        } catch (e: Exception) {
            FaceFindings(emptyList(), "Failed to parse PimEyes results: ${e.message}")
        }
    }

    fun faceCheck(html: String): FaceFindings {
        // Parse FaceCheck.id results
        return try {
            val json = parseOrNull(html)
            val results = (json?.prop("results") as? JsonArray)?.mapNotNull { item ->
                val url = item.str("url") ?: return@mapNotNull null
                val similarity = (item.prop("similarity") as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0
                FaceMatch(
                    engine = FaceSearchEngine.FaceCheck,
                    url = url,
                    title = item.str("title") ?: extractDomain(url),
                    platform = extractPlatform(url),
                    similarity = similarity
                )
            }?.take(50) ?: emptyList()
            FaceFindings(results)
        } catch (e: Exception) {
            FaceFindings(emptyList(), "Failed to parse FaceCheck results: ${e.message}")
        }
    }

    fun betaFace(html: String): FaceFindings {
        // Parse BetaFace API results
        return try {
            val json = parseOrNull(html)
            val results = (json?.prop("matches") as? JsonArray)?.mapNotNull { item ->
                val url = item.str("url") ?: return@mapNotNull null
                val similarity = (item.prop("similarity") as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0
                FaceMatch(
                    engine = FaceSearchEngine.BetaFace,
                    url = url,
                    title = item.str("name") ?: extractDomain(url),
                    profile = item.str("profile"),
                    platform = extractPlatform(url),
                    similarity = similarity
                )
            }?.take(50) ?: emptyList()
            FaceFindings(results)
        } catch (e: Exception) {
            FaceFindings(emptyList(), "Failed to parse BetaFace results: ${e.message}")
        }
    }

    private fun isValidProfileUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        val host = parsed.host.lowercase()
        // Filter to social media and profile sites
        val profiles = listOf(
            "instagram.com", "facebook.com", "twitter.com", "x.com", "linkedin.com",
            "tiktok.com", "youtube.com", "pinterest.com", "snapchat.com", "reddit.com",
            "imgur.com", "flickr.com", "github.com", "vimeo.com", "dailymotion.com"
        )
        return profiles.any { host.contains(it) } || "profile" in host || "user" in host
    }

    private fun extractDomain(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        val host = parsed.host.removePrefix("www.")
        val path = parsed.encodedPath.trim('/').split('/').firstOrNull().orEmpty()
        return if (path.isNotEmpty()) "$host/$path" else host
    }

    private fun extractPlatform(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return ""
        val host = parsed.host.lowercase()
        return when {
            "instagram.com" in host -> "Instagram"
            "facebook.com" in host -> "Facebook"
            "twitter.com" in host || "x.com" in host -> "Twitter/X"
            "linkedin.com" in host -> "LinkedIn"
            "tiktok.com" in host -> "TikTok"
            "youtube.com" in host -> "YouTube"
            "pinterest.com" in host -> "Pinterest"
            "snapchat.com" in host -> "Snapchat"
            "reddit.com" in host -> "Reddit"
            "github.com" in host -> "GitHub"
            else -> ""
        }
    }
}

/** Merge face recognition results from multiple services. */
fun mergeFaceMatches(findings: Collection<FaceFindings>): List<FaceMatch> {
    val byUrl = LinkedHashMap<String, MutableList<FaceMatch>>()
    for (f in findings) {
        f.matches.forEach { match ->
            byUrl.getOrPut(match.url) { mutableListOf() } += match
        }
    }
    return byUrl.values
        .map { matches ->
            matches.maxByOrNull { it.similarity } ?: matches.first()
        }
        .sortedWith(compareByDescending { it.similarity }.thenBy { it.platform })
}
