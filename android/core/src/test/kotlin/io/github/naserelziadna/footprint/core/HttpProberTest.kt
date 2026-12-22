package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.GzipSink
import okio.buffer
import java.io.InterruptedIOException
import java.net.Proxy
import kotlin.test.*

class HttpProberTest {
    private val server = MockWebServer()
    private val prober = HttpProber(Settings(timeoutSeconds = 1))

    @AfterTest fun close() {
        prober.close()
        server.shutdown()
    }

    private fun send(request: ProbeRequest) = runBlocking { prober.send(request) }
    private fun url(path: String) = server.url(path).toString()

    @Test fun `redirects are reported or followed as asked`() {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/login")) }
        server.enqueue(MockResponse().setBody("login page"))
        val direct = send(ProbeRequest(url("/a")))
        assertEquals(302 to "/login", direct.status to direct.location)
        val followed = send(ProbeRequest(url("/a"), method = "POST", body = "x=1", followRedirects = true))
        assertEquals(200 to url("/login"), followed.status to followed.finalUrl)
        assertEquals("login page", followed.body)
        repeat(2) { server.takeRequest() }
        assertEquals("GET /login HTTP/1.1", server.takeRequest().requestLine)
    }

    @Test fun `redirect loops end`() {
        repeat(11) { server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "/loop")) }
        assertEquals(301, send(ProbeRequest(url("/loop"), followRedirects = true)).status)
        assertEquals(11, server.requestCount)
    }

    @Test fun `sends headers and exact content type, decompresses gzip`() {
        val zipped = Buffer().also { b -> GzipSink(b).buffer().use { it.writeUtf8("héllo") } }
        server.enqueue(MockResponse().setHeader("Content-Encoding", "gzip").setBody(zipped))
        val r = send(ProbeRequest(url("/"), method = "POST", body = "{}", headers = mapOf("X-A" to "1", "Accept-Encoding" to "gzip, br", "accept" to "text/x")))
        assertEquals("héllo", r.body)
        val sent = server.takeRequest()
        assertEquals("application/json", sent.getHeader("Content-Type"))
        assertEquals("1", sent.getHeader("X-A"))
        assertEquals(listOf("text/x"), sent.headers.values("Accept"))
        assertEquals("gzip", sent.getHeader("Accept-Encoding"))
        assertEquals("{}", sent.body.readUtf8())
    }

    @Test fun `large bodies are cut`() {
        server.enqueue(MockResponse().setBody("x".repeat(3 * 1024 * 1024)))
        assertEquals(HttpProber.MAX_BODY_BYTES.toInt(), send(ProbeRequest(url("/"))).body.length)
    }

    @Test fun `silent servers time out and cancelling is immediate`() {
        repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        assertFailsWith<InterruptedIOException> { send(ProbeRequest(url("/"))) }
        runBlocking {
            val job = async { prober.send(ProbeRequest(url("/"))) }
            delay(100)
            val started = System.nanoTime()
            job.cancelAndJoin()
            assertTrue(System.nanoTime() - started < 500_000_000)
        }
    }

    @Test fun `proxy addresses`() {
        assertNull(parseProxy(" "))
        assertEquals(Proxy.Type.SOCKS, parseProxy("socks5://127.0.0.1:9050")!!.type())
        assertEquals(Proxy.Type.HTTP, parseProxy("127.0.0.1:8080")!!.type())
        for (bad in listOf("ftp://x:1", "socks5://127.0.0.1", "http://u:p@h:1", "not a proxy")) {
            assertFailsWith<IllegalArgumentException>(bad) { parseProxy(bad) }
        }
    }
}
