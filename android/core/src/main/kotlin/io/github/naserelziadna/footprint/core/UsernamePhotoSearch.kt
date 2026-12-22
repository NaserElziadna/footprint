package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Services for finding photos associated with a username. */
enum class PhotoSearchSource(
    val title: String,
    val description: String,
) {
    GoogleImages("Google Images", "Find photos indexed by Google associated with a username"),
    SocialMedia("Social Media", "Profile pictures and photos from Instagram, Twitter, TikTok, etc."),
    WebArchive("Web Archive", "Historical photos from cached versions of profiles"),
    MetadataSearch("Metadata Search", "Find photos with username in metadata or EXIF data"),
}

data class UsernamePhoto(
    val source: PhotoSearchSource,
    val url: String,
    val title: String,
    val thumbnail: String? = null,
    val website: String = "",
    val date: String? = null,
    val profile: String? = null,
) {
    val site: String get() = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: url
}

class UsernamePhotoFindings(val photos: List<UsernamePhoto>, val profileUrls: List<String> = emptyList(), val error: String? = null)

/** Searches for photos associated with a username. */
class UsernamePhotoSearcher(settings: Settings) : AutoCloseable {
    private val client = OkHttpClient.Builder().proxyFrom(settings.proxy)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    suspend fun search(username: String, sources: Set<PhotoSearchSource> = PhotoSearchSource.entries.toSet()): UsernamePhotoFindings {
        val allPhotos = mutableListOf<UsernamePhoto>()
        val profiles = mutableListOf<String>()

        try {
            if (PhotoSearchSource.GoogleImages in sources) {
                val (photos, urls) = searchGoogleImages(username)
                allPhotos.addAll(photos)
                profiles.addAll(urls)
            }

            if (PhotoSearchSource.SocialMedia in sources) {
                val (photos, urls) = searchSocialMedia(username)
                allPhotos.addAll(photos)
                profiles.addAll(urls)
            }

            if (PhotoSearchSource.WebArchive in sources) {
                val (photos, urls) = searchWebArchive(username)
                allPhotos.addAll(photos)
                profiles.addAll(urls)
            }

            if (PhotoSearchSource.MetadataSearch in sources) {
                val (photos, urls) = searchMetadata(username)
                allPhotos.addAll(photos)
                profiles.addAll(urls)
            }

            return UsernamePhotoFindings(
                allPhotos.distinctBy { it.url },
                profiles.distinct()
            )
        } catch (e: Exception) {
            return UsernamePhotoFindings(emptyList(), profiles, "Search failed: ${e.message}")
        }
    }

    private suspend fun searchGoogleImages(username: String): Pair<List<UsernamePhoto>, List<String>> {
        return try {
            val html = sendRequest("https://www.google.com/search?q=$username&tbm=isch", username)
            PhotoSearchParsers.googleImages(html, username)
        } catch (e: Exception) {
            Pair(emptyList(), emptyList())
        }
    }

    private suspend fun searchSocialMedia(username: String): Pair<List<UsernamePhoto>, List<String>> {
        val photos = mutableListOf<UsernamePhoto>()
        val profiles = mutableListOf<String>()

        // Check major platforms
        val platforms = listOf(
            "instagram.com/$username" to "Instagram",
            "twitter.com/$username" to "Twitter/X",
            "tiktok.com/@$username" to "TikTok",
            "facebook.com/$username" to "Facebook",
            "linkedin.com/in/$username" to "LinkedIn",
            "youtube.com/@$username" to "YouTube",
            "pinterest.com/$username" to "Pinterest",
            "github.com/$username" to "GitHub",
            "reddit.com/user/$username" to "Reddit",
        )

        for ((url, platform) in platforms) {
            try {
                val html = sendRequest("https://$url", username)
                val (found, prof) = PhotoSearchParsers.extractFromProfile(html, username, platform)
                photos.addAll(found)
                prof?.let { profiles.add(it) }
            } catch (e: Exception) {
                // Silently skip if profile not found
            }
        }

        return Pair(photos, profiles)
    }

    private suspend fun searchWebArchive(username: String): Pair<List<UsernamePhoto>, List<String>> {
        return try {
            val html = sendRequest("https://web.archive.org/web/*/$username/", username)
            PhotoSearchParsers.webArchive(html, username)
        } catch (e: Exception) {
            Pair(emptyList(), emptyList())
        }
    }

    private suspend fun searchMetadata(username: String): Pair<List<UsernamePhoto>, List<String>> {
        // Search for photos with username in metadata
        // This would require specialized metadata search APIs
        return Pair(emptyList(), emptyList())
    }

    private suspend fun sendRequest(url: String, username: String): String = runInterruptible(Dispatchers.IO) {
        client.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", Settings.USER_AGENT)
                .build()
        ).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body!!.string()
        }
    }

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }
}

/** Parse username photo search results. */
object PhotoSearchParsers {
    private val tag = Regex("<[^>]+>")
    private val href = Regex("""(?:src|href)=["']([^"']+)["']""")
    private val imgSrc = Regex("""<img[^>]*?src=["']([^"']+)["']""")

    fun googleImages(html: String, username: String): Pair<List<UsernamePhoto>, List<String>> {
        return try {
            val photos = mutableListOf<UsernamePhoto>()
            imgSrc.findAll(html).take(50).forEach { match ->
                val url = match.groupValues[1]
                if (url.startsWith("http") && !url.contains("google")) {
                    photos += UsernamePhoto(
                        source = PhotoSearchSource.GoogleImages,
                        url = url,
                        title = username,
                        thumbnail = url,
                        website = url.toHttpUrlOrNull()?.host.orEmpty()
                    )
                }
            }
            Pair(photos, emptyList())
        } catch (e: Exception) {
            Pair(emptyList(), emptyList())
        }
    }

    fun extractFromProfile(html: String, username: String, platform: String): Pair<List<UsernamePhoto>, String?> {
        return try {
            val photos = mutableListOf<UsernamePhoto>()
            var profileUrl: String? = null

            imgSrc.findAll(html).take(20).forEach { match ->
                val url = match.groupValues[1]
                if (url.startsWith("http")) {
                    photos += UsernamePhoto(
                        source = PhotoSearchSource.SocialMedia,
                        url = url,
                        title = "$platform - $username",
                        thumbnail = url,
                        website = platform,
                        profile = username
                    )
                }
            }

            // Try to find profile URL
            href.findAll(html).firstOrNull { "//$platform" in it.groupValues[1] }?.let {
                profileUrl = it.groupValues[1]
            }

            Pair(photos, profileUrl)
        } catch (e: Exception) {
            Pair(emptyList(), null)
        }
    }

    fun webArchive(html: String, username: String): Pair<List<UsernamePhoto>, List<String>> {
        return try {
            val photos = mutableListOf<UsernamePhoto>()
            val profiles = mutableListOf<String>()

            imgSrc.findAll(html).take(50).forEach { match ->
                val url = match.groupValues[1]
                if (url.startsWith("http")) {
                    // Extract date from web.archive.org URLs
                    val date = Regex("""(\d{4})/(\d{2})/(\d{2})""").find(url)?.groupValues?.let {
                        "${it[1]}-${it[2]}-${it[3]}"
                    }
                    photos += UsernamePhoto(
                        source = PhotoSearchSource.WebArchive,
                        url = url,
                        title = "Archived - $username",
                        thumbnail = url,
                        website = "Internet Archive",
                        date = date
                    )
                }
            }

            Pair(photos, profiles)
        } catch (e: Exception) {
            Pair(emptyList(), emptyList())
        }
    }
}

/** Merge username photo results from multiple sources. */
fun mergeUsernamePhotos(findings: Collection<UsernamePhotoFindings>): Pair<List<UsernamePhoto>, List<String>> {
    val photos = findings.flatMap { it.photos }.distinctBy { it.url }
    val profiles = findings.flatMap { it.profileUrls }.distinct()
    return Pair(photos, profiles)
}
