package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImageSearchTest {
    private val jpeg = byteArrayOf(-1, -40, 0, 13, 10, 127)

    @Test
    fun `image links are escaped`() = assertEquals(
        "https://yandex.com/images/search?rpt=imageview&url=https%3A%2F%2Fa.example%2Fx.jpg%3Fa%3D1%26b%3D2",
        ImageSearch.urlFor(ImageEngine.Yandex, "https://a.example/x.jpg?a=1&b=2"),
    )

    @Test
    fun `upload page carries the picture`() {
        val page = ImageSearch.uploadPage(ImageEngine.Google, jpeg)!!
        assertTrue("/9gADQp/" in page && "encoded_image" in page)
        assertNull(ImageSearch.uploadPage(ImageEngine.Yandex, jpeg))
    }

    @Test
    fun `yandex upload sends the bytes and opens the stored picture`() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody("""{"image_shard":175,"image_id":"AbC"}"""))
        val page = runBlocking { ImageSearch.uploadToYandex(jpeg, Settings(), server.url("/up")) }
        assertEquals("https://yandex.com/images/search?rpt=imageview&cbir_id=175%2FAbC", page)
        assertContentEquals(jpeg, server.takeRequest().body.readByteArray())
    }

    @Test
    fun `unusable yandex answers are errors`() = MockWebServer().use { server ->
        val answers = listOf("<html>captcha</html>", "{}", "[]", "{\"image_shard\":{},\"image_id\":\"x\"}")
        answers.forEach { server.enqueue(MockResponse().setBody(it)) }
        server.enqueue(MockResponse().setResponseCode(403))
        repeat(answers.size + 1) {
            assertFailsWith<IOException> { runBlocking { ImageSearch.uploadToYandex(jpeg, Settings(), server.url("/up")) } }
        }
    }
}
