package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ProbeRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val bodyContentType: String = "application/json",
    val followRedirects: Boolean = false,
)

data class ProbeResponse(
    val status: Int,
    val body: String,
    val finalUrl: String,
    val elapsedMs: Long,
    val location: String? = null,
)

fun interface Prober {
    suspend fun send(request: ProbeRequest): ProbeResponse
}

/** Performs site checks over HTTP. Thread-safe; share one instance per search. */
class HttpProber(settings: Settings) : Prober, AutoCloseable {
    private val client = OkHttpClient.Builder()
        .proxyFrom(settings.proxy)
        .callTimeout(settings.timeoutSeconds.coerceAtLeast(1).toLong(), TimeUnit.SECONDS)
        // Redirects are followed by hand, because OkHttp cannot allow http -> https while refusing the reverse.
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
        .apply {
            dispatcher.maxRequests = settings.concurrency.coerceAtLeast(1)
            dispatcher.maxRequestsPerHost = 8
        }

    override suspend fun send(request: ProbeRequest): ProbeResponse {
        val started = System.nanoTime()
        var url = request.url.toHttpUrl()
        var method = request.method.uppercase()
        var body = request.body
        var hops = 0
        while (true) {
            val r = client.newCall(build(request, url, method, body)).await()
            val next = if (request.followRedirects && hops < MAX_REDIRECTS) redirectTarget(url, r) else null
            if (next == null) {
                return ProbeResponse(r.status, r.body, url.toString(), (System.nanoTime() - started) / 1_000_000, r.location)
            }
            if (method == "POST" && r.status in 300..302 || method != "HEAD" && r.status == 303) {
                method = "GET"
                body = null
            }
            url = next
            hops++
        }
    }

    private fun redirectTarget(from: HttpUrl, r: RawResponse): HttpUrl? {
        if (r.status !in REDIRECTS) return null
        val to = r.location?.let(from::resolve) ?: return null
        return to.takeUnless { from.isHttps && !it.isHttps }
    }

    private fun build(request: ProbeRequest, url: HttpUrl, method: String, body: String?): Request {
        val headers = Headers.Builder()
            .set("User-Agent", Settings.USER_AGENT)
            .set("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
            .set("Accept-Language", "en-US,en;q=0.9")
        var contentType = request.bodyContentType
        for ((key, value) in request.headers) {
            when {
                key.equals("Content-Type", ignoreCase = true) -> contentType = value
                key.startsWith("Content-", ignoreCase = true) -> Unit // derived from the body
                // OkHttp only decompresses transparently when it chose the encoding itself.
                key.equals("Accept-Encoding", ignoreCase = true) -> Unit
                else -> headers.set(key.trim(), value.trim())
            }
        }
        val payload = when {
            method == "GET" || method == "HEAD" -> null // OkHttp cannot send a body with these
            // Encoded by hand: the String overload would append a charset to the content type.
            else -> (body ?: "").toByteArray().toRequestBody(contentType.toMediaTypeOrNull())
        }
        return Request.Builder().url(url).headers(headers.build()).method(method, payload).build()
    }

    override fun close() {
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private class RawResponse(val status: Int, val body: String, val location: String?)

    private suspend fun Call.await(): RawResponse = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use { RawResponse(it.code, it.readLimited(), it.header("Location")) }
                }
                result.fold(cont::resume, cont::resumeWithException)
            }
        })
    }

    private fun Response.readLimited(): String {
        val body = body ?: return ""
        val source = body.source()
        val buffer = Buffer()
        while (buffer.size < MAX_BODY_BYTES) {
            if (source.read(buffer, MAX_BODY_BYTES - buffer.size) == -1L) break
        }
        return buffer.readString(body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
    }

    companion object {
        const val MAX_BODY_BYTES = 2L * 1024 * 1024
        private const val MAX_REDIRECTS = 10
        private val REDIRECTS = setOf(300, 301, 302, 303, 307, 308)
    }
}

/**
 * Parses a proxy address such as `http://127.0.0.1:8080` or `socks5://127.0.0.1:9050`; null when blank.
 * @throws IllegalArgumentException for anything else, so a typo never silently means a direct connection.
 */
fun parseProxy(address: String): Proxy? {
    if (address.isBlank()) return null
    val uri = try {
        URI(address.trim().let { if ("://" in it) it else "http://$it" })
    } catch (e: URISyntaxException) {
        throw IllegalArgumentException("Invalid proxy address: ${address.trim()}", e)
    }
    val type = when (uri.scheme?.lowercase()) {
        "http" -> Proxy.Type.HTTP
        "socks", "socks4", "socks5", "socks5h" -> Proxy.Type.SOCKS
        else -> throw IllegalArgumentException("Unsupported proxy type: use http:// or socks5://")
    }
    require(uri.userInfo == null) { "Proxies with a username and password are not supported" }
    require(!uri.host.isNullOrEmpty() && uri.port in 1..65535) { "The proxy needs a host and a port" }
    return Proxy(type, InetSocketAddress.createUnresolved(uri.host, uri.port))
}

internal fun OkHttpClient.Builder.proxyFrom(address: String): OkHttpClient.Builder =
    apply { parseProxy(address)?.let(::proxy) }
