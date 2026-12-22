package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** A site that finds where a picture appears online. Its result page is meant to be shown in a browser view. */
enum class ImageEngine(val title: String, val description: String) {
    Google("Google Lens", "Objects, places, products and pages with the same or similar pictures"),
    Yandex("Yandex Images", "Same and similar pictures; strong on faces and places"),
    TinEye("TinEye", "Exact and edited copies of the picture, and where it appeared first"),
}

object ImageSearch {
    private val yandexUpload = "https://yandex.com/images-apphost/image-download".toHttpUrl()

    /** The result page for a picture that is already online. */
    fun urlFor(engine: ImageEngine, imageUrl: String): String {
        val page = when (engine) {
            ImageEngine.Google -> "https://lens.google.com/uploadbyurl"
            ImageEngine.Yandex -> "https://yandex.com/images/search?rpt=imageview"
            ImageEngine.TinEye -> "https://tineye.com/search"
        }
        return page.toHttpUrl().newBuilder().addQueryParameter("url", imageUrl).build().toString()
    }

    /** A page that posts [jpeg] to the engine as soon as it is opened, or null for Yandex (see [uploadToYandex]). */
    fun uploadPage(engine: ImageEngine, jpeg: ByteArray): String? {
        val (action, field) = when (engine) {
            ImageEngine.Google -> "https://lens.google.com/v3/upload" to "encoded_image"
            ImageEngine.TinEye -> "https://tineye.com/search" to "image"
            ImageEngine.Yandex -> return null
        }
        return """
            <!DOCTYPE html><meta name="viewport" content="width=device-width"><p>Sending the picture…</p>
            <form method="post" enctype="multipart/form-data" action="$action"><input type="file" name="$field" hidden></form>
            <script>
            const bytes = Uint8Array.from(atob("${Base64.getEncoder().encodeToString(jpeg)}"), c => c.charCodeAt(0));
            const files = new DataTransfer();
            files.items.add(new File([bytes], "image.jpg", { type: "image/jpeg" }));
            document.querySelector("input").files = files.files;
            document.querySelector("form").submit();
            </script>
        """.trimIndent()
    }

    /** Uploads [jpeg] to Yandex and returns its result page. */
    @Throws(IOException::class)
    suspend fun uploadToYandex(jpeg: ByteArray, settings: Settings, endpoint: HttpUrl = yandexUpload): String {
        val url = endpoint.newBuilder()
            .addQueryParameter("cbird", "111")
            .addQueryParameter("images_avatars_size", "preview")
            .addQueryParameter("images_avatars_namespace", "images-cbir")
            .build()
        val request = Request.Builder().url(url).header("User-Agent", Settings.USER_AGENT)
            .post(jpeg.toRequestBody("image/jpeg".toMediaType())).build()
        val client = OkHttpClient.Builder().proxyFrom(settings.proxy).callTimeout(60, TimeUnit.SECONDS).build()
        val body = try {
            runInterruptible(Dispatchers.IO) {
                client.newCall(request).execute().use {
                    if (!it.isSuccessful) throw IOException("Yandex answered HTTP ${it.code}")
                    it.body!!.string()
                }
            }
        } finally {
            client.connectionPool.evictAll()
        }
        val id = try {
            val json = Json.parseToJsonElement(body).jsonObject
            json.getValue("image_shard").jsonPrimitive.content + "/" + json.getValue("image_id").jsonPrimitive.content
        } catch (e: SerializationException) {
            throw IOException("Yandex sent an unexpected answer", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Yandex sent an unexpected answer", e)
        } catch (e: NoSuchElementException) {
            throw IOException("Yandex sent an unexpected answer", e)
        }
        return "https://yandex.com/images/search?rpt=imageview".toHttpUrl().newBuilder().addQueryParameter("cbir_id", id).build().toString()
    }
}
