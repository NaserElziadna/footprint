package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.bool
import io.github.naserelziadna.footprint.core.engines.int
import io.github.naserelziadna.footprint.core.engines.parseOrNull
import io.github.naserelziadna.footprint.core.engines.prop
import io.github.naserelziadna.footprint.core.engines.str
import io.github.naserelziadna.footprint.core.engines.strList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A service that finds where a picture appears online. */
enum class ImageEngine(
    val title: String,
    val description: String,
    /** These only answer to a real browser, so the app asks them through a browser view (see [BrowserScripts]). */
    val inBrowser: Boolean = false,
) {
    Google("Google Lens", "Pages, products and places across the web", inBrowser = true),
    Yandex("Yandex", "Pages with the same or a similar picture"),
    TinEye("TinEye", "Exact and edited copies of the picture", inBrowser = true),
    SauceNao("SauceNAO", "Artwork: ArtStation, Pixiv, DeviantArt, X and more"),
    Iqdb("IQDB", "Anime and game art boards"),
    TraceMoe("trace.moe", "Which anime episode a screenshot is from"),
}

data class ImageMatch(
    val engine: ImageEngine,
    val url: String,
    val title: String,
    val thumbnail: String? = null,
    val detail: String = "",
    /** The service says this is the same picture, not merely a similar one. */
    val exact: Boolean = false,
) {
    val site: String get() = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: url
}

/** One page, with every service that found it. */
data class MergedMatch(val best: ImageMatch, val engines: List<ImageEngine>, val exact: Boolean)

/** What one service answered. [labels] are its guesses of what the picture shows. */
class ImageFindings(val matches: List<ImageMatch>, val labels: List<String> = emptyList())

/** The service wants to see a person before it answers. */
class RobotCheckException(engine: ImageEngine) : IOException("${engine.title} asked for a robot check")

/** A client for thumbnails that respects the proxy from the settings. */
fun pictureClient(settings: Settings): OkHttpClient = OkHttpClient.Builder().proxyFrom(settings.proxy).callTimeout(30, TimeUnit.SECONDS)
    .addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", Settings.USER_AGENT).build()) }.build()

/** Asks the services that answer without a browser. */
class ImageSearcher(settings: Settings, private val baseUrl: HttpUrl? = null) : AutoCloseable {
    private val client = OkHttpClient.Builder().proxyFrom(settings.proxy)
        .readTimeout(60, TimeUnit.SECONDS) // IQDB queues searches when it is busy
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    suspend fun search(engine: ImageEngine, jpeg: ByteArray, includeAdult: Boolean = false): ImageFindings = when (engine) {
        ImageEngine.Yandex -> yandex(jpeg)
        ImageEngine.SauceNao -> ImageParsers.sauceNao(
            send(engine, "https://saucenao.com/search.php", form(jpeg, "hide" to if (includeAdult) "0" else "3")),
        )
        ImageEngine.Iqdb -> ImageParsers.iqdb(send(engine, "https://iqdb.org/", form(jpeg)), includeAdult)
        ImageEngine.TraceMoe ->
            ImageParsers.traceMoe(send(engine, "https://api.trace.moe/search?anilistInfo&cutBorders", jpeg.toRequestBody(JPEG)), includeAdult)
        ImageEngine.Google, ImageEngine.TinEye -> error("${engine.title} needs a browser")
    }

    /** Downloads a picture from the web. */
    suspend fun download(url: String): ByteArray = runInterruptible(Dispatchers.IO) {
        client.newCall(request(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The site answered HTTP ${response.code}")
            val source = response.body!!.source()
            if (source.request(MAX_PICTURE_BYTES + 1)) throw IOException("The picture is too big")
            source.buffer.readByteArray()
        }
    }

    private suspend fun yandex(jpeg: ByteArray): ImageFindings {
        val upload = "https://yandex.com/images-apphost/image-download?cbird=111&images_avatars_size=preview&images_avatars_namespace=images-cbir"
        val json = parseOrNull(send(ImageEngine.Yandex, upload, jpeg.toRequestBody(JPEG)))
        val shard = json?.int("image_shard")
        val id = json?.str("image_id")
        if (shard == null || id == null) throw IOException("Yandex sent an unexpected answer")
        val page = "https://yandex.com/images/search?rpt=imageview&cbir_page=sites".toHttpUrl().newBuilder()
            .addQueryParameter("cbir_id", "$shard/$id").build()
        return ImageParsers.yandex(send(ImageEngine.Yandex, page.toString(), null))
    }

    private fun form(jpeg: ByteArray, vararg fields: Pair<String, String>) = MultipartBody.Builder().setType(MultipartBody.FORM)
        .apply { fields.forEach { (name, value) -> addFormDataPart(name, value) } }
        .addFormDataPart("file", "image.jpg", jpeg.toRequestBody(JPEG))
        .build()

    private suspend fun send(engine: ImageEngine, url: String, body: RequestBody?): String = runInterruptible(Dispatchers.IO) {
        client.newCall(request(url).method(if (body == null) "GET" else "POST", body).build()).execute().use { response ->
            val text = response.body!!.string()
            when {
                "/showcaptcha" in response.request.url.encodedPath || "Just a moment..." in text.take(3000) -> throw RobotCheckException(engine)
                response.code == 429 || response.code == 402 -> throw IOException("${engine.title}: search limit reached, try again later")
                !response.isSuccessful -> throw IOException("${engine.title} answered HTTP ${response.code}")
            }
            text
        }
    }

    private fun request(url: String): Request.Builder {
        val real = url.toHttpUrl()
        val target = baseUrl?.newBuilder()?.encodedPath(real.encodedPath)?.encodedQuery(real.encodedQuery)?.build() ?: real
        return Request.Builder().url(target).header("User-Agent", Settings.USER_AGENT).header("Accept-Language", "en-US,en;q=0.9")
    }

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    private companion object {
        val JPEG = "image/jpeg".toMediaType()
        const val MAX_PICTURE_BYTES = 25L * 1024 * 1024
    }
}

/** Turn each service's answer into matches. They throw [IOException] when the answer is not recognised. */
object ImageParsers {
    private val state = Regex("""data-state="([^"]*cbirSites[^"]*)"""")
    private val tag = Regex("<[^>]+>")
    private val spaces = Regex("""\s+""")
    private val href = Regex("""<a\s[^>]*?href=["']([^"']+)["']""")

    fun yandex(html: String): ImageFindings {
        val root = state.findAll(html).firstNotNullOfOrNull { parseOrNull(Html.decode(it.groupValues[1]))?.prop("initialState") }
            ?: throw IOException("Yandex sent an unexpected answer")
        val copies = listOf("large_dups", "medium_dups", "small_dups").flatMap { size ->
            root.prop("cbirOtherSizes")?.prop("items")?.prop(size).items().mapNotNull {
                val url = absolute(it.str("url")) ?: return@mapNotNull null
                // The big ones would cost a lot of mobile data as thumbnails.
                ImageMatch(ImageEngine.Yandex, url, "Same picture", url.takeIf { size == "small_dups" }, it.str("text").orEmpty(), exact = true)
            }
        }
        val pages = root.prop("cbirSites")?.prop("sites").items().mapNotNull {
            val url = absolute(it.str("url")) ?: return@mapNotNull null
            ImageMatch(
                ImageEngine.Yandex, withoutTracking(url), it.str("title").orEmpty().trim(),
                absolute(it.prop("thumb")?.str("url")), it.str("description").orEmpty().trim(),
            )
        }
        val labels = root.prop("cbirTags")?.prop("tags").items().mapNotNull { it.str("text") }
        // Many labels come in Russian and in English: show the ones in Latin letters first.
        return ImageFindings(pages + copies, labels.sortedBy { label -> label.any { it in '\u0400'..'\u04FF' } })
    }

    fun sauceNao(html: String): ImageFindings {
        if ("saucenao" !in html.lowercase()) throw IOException("SauceNAO sent an unexpected answer")
        // Weak matches carry the class "result hidden" and are left out, as on the site itself.
        val blocks = html.split("<div class=\"result\"").drop(1).map { it.substringBefore("<div class=\"result hidden") }
        return ImageFindings(blocks.mapNotNull { block ->
            val content = block.substringAfter("resultmatchinfo", "")
            val url = href.findAll(content).mapNotNull { absolute(Html.decode(it.groupValues[1])) }.firstOrNull { "saucenao.com" !in it }
                ?: return@mapNotNull null
            val image = Regex("""<img[^>]*?(?:data-src|src)="(https:[^"]+)"""").find(block)?.groupValues?.get(1)
            val similarity = Regex("""resultsimilarityinfo">([^<]+)""").find(block)?.groupValues?.get(1).orEmpty()
            val title = text(content.substringAfter("resulttitle\">", "").substringBefore("</div>"))
            ImageMatch(
                ImageEngine.SauceNao, url, title, image?.let(Html::decode),
                listOf("$similarity similar", text(content.substringAfter("resultcontentcolumn\">", "").substringBefore("</div>")))
                    .filter { it.isNotBlank() }.joinToString(" · "),
            )
        })
    }

    fun iqdb(html: String, includeAdult: Boolean): ImageFindings {
        val pages = Regex("""id=["']pages["']""").find(html) ?: throw IOException("IQDB sent an unexpected answer")
        if ("No relevant matches" in html) return ImageFindings(emptyList()) // what follows are unrelated look-alikes
        val matches = html.substring(pages.range.last).split("<table").mapNotNull { table ->
            if (!Regex("<th>(Best|Additional|Possible) match").containsMatchIn(table)) return@mapNotNull null
            if (!includeAdult && "[Safe]" !in table) return@mapNotNull null
            val url = absolute(href.find(table)?.groupValues?.get(1)?.let(Html::decode)) ?: return@mapNotNull null
            val image = Regex("""<img src=["']([^"']+)["']""").find(table)?.groupValues?.get(1)
            val similarity = Regex("""(\d+)% similarity""").find(table)?.groupValues?.get(1)?.toInt() ?: 0
            if (similarity < 70) return@mapNotNull null
            val tags = Regex("""Tags: ([^"'>]+)""").find(table)?.groupValues?.get(1)?.let(Html::decode).orEmpty()
            ImageMatch(
                ImageEngine.Iqdb, url, tags.replace('_', ' ').take(120), image?.let { "https://iqdb.org$it" },
                "$similarity% similar", exact = similarity >= 90,
            )
        }
        return ImageFindings(matches)
    }

    fun traceMoe(body: String, includeAdult: Boolean): ImageFindings {
        val json = parseOrNull(body)
        val results = json?.prop("result") as? JsonArray ?: throw IOException("trace.moe sent an unexpected answer")
        val matches = results.mapNotNull {
            // The service itself says that anything below 90% is likely wrong.
            val similarity = (it.prop("similarity") as? JsonPrimitive)?.doubleOrNull?.takeIf { s -> s >= 0.9 } ?: return@mapNotNull null
            val anime = it.prop("anilist") ?: return@mapNotNull null
            if (!includeAdult && anime.bool("isAdult")) return@mapNotNull null
            val title = anime.prop("title")
            val url = absolute(anime.str("siteUrl")) ?: "https://anilist.co/anime/${anime.int("id") ?: return@mapNotNull null}"
            val at = (it.prop("from") as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0
            val episode = (it.prop("episode") as? JsonPrimitive)?.content?.takeIf { e -> e != "null" }
            ImageMatch(
                ImageEngine.TraceMoe, url, title?.str("english") ?: title?.str("romaji") ?: title?.str("native").orEmpty(), absolute(it.str("image")),
                listOfNotNull(episode?.let { e -> "Episode $e" }, "at %d:%02d".format(Locale.ROOT, at / 60, at % 60), "${(similarity * 100).toInt()}% similar")
                    .joinToString(" · "),
            )
        }
        return ImageFindings(matches.distinctBy { it.url })
    }

    internal fun JsonElement?.items(): List<JsonElement> = (this as? JsonArray).orEmpty()

    internal fun absolute(url: String?): String? = url?.let { if (it.startsWith("//")) "https:$it" else it }
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.takeIf { it.toHttpUrlOrNull() != null }

    private fun withoutTracking(url: String): String {
        val parsed = url.toHttpUrl()
        if (parsed.queryParameterNames.none { it.startsWith("utm_") }) return url
        val builder = parsed.newBuilder()
        parsed.queryParameterNames.filter { it.startsWith("utm_") }.forEach(builder::removeAllQueryParameters)
        return builder.build().toString().removeSuffix("?")
    }

    private fun text(html: String) = spaces.replace(Html.decode(tag.replace(html.replace("<br", " <br"), "")), " ").trim()
}

/** Joins the answers of several services: one entry per page, the most convincing first. */
fun mergeMatches(findings: Collection<ImageFindings>): List<MergedMatch> {
    class Found(val match: ImageMatch, val position: Int)

    val byPage = LinkedHashMap<String, MutableList<Found>>()
    for (f in findings) f.matches.forEachIndexed { i, m ->
        val url = m.url.toHttpUrlOrNull()
        val key = if (url == null) m.url else m.site + url.encodedPath.trimEnd('/') + "?" + url.encodedQuery.orEmpty()
        byPage.getOrPut(key) { mutableListOf() } += Found(m, i)
    }
    return byPage.values
        .map { all ->
            val best = all.firstOrNull { it.match.thumbnail != null && it.match.title.isNotEmpty() } ?: all.first()
            all.minOf { it.position } to MergedMatch(best.match, all.map { it.match.engine }.distinct().sorted(), all.any { it.match.exact })
        }
        // By position, so that every service gets its best answers near the top.
        .sortedWith(compareByDescending<Pair<Int, MergedMatch>> { it.second.engines.size }.thenBy { it.first }.thenBy { it.second.best.engine })
        .map { it.second }
}
