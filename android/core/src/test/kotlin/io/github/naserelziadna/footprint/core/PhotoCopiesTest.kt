package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhotoCopiesTest {
    /** A smooth random scene that can be drawn at any size and position. */
    private class Scene(seed: Int) {
        private val waves = Random(seed).let { r -> List(14) { doubleArrayOf(r.nextDouble(-6.0, 6.0), r.nextDouble(-6.0, 6.0), r.nextDouble(0.0, 6.3), r.nextDouble(0.3, 1.0)) } }
        fun at(x: Double, y: Double) = 128 + 14 * waves.sumOf { (fx, fy, phase, size) -> size * sin(PI * (fx * x + fy * y) + phase) }
        fun draw(w: Int, h: Int, left: Double = 0.0, top: Double = 0.0, width: Double = 1.0, height: Double = 1.0) =
            GrayPicture(w, h, IntArray(w * h) { at(left + width * (it % w + 0.5) / w, top + height * (it / w + 0.5) / h).toInt().coerceIn(0, 255) })
    }

    @Test
    fun `resized cropped and framed copies match`() {
        val scene = Scene(1)
        val photo = scene.draw(160, 160)
        assertTrue(SamePhoto.matches(photo, scene.draw(70, 70)))
        assertTrue(SamePhoto.matches(photo, scene.draw(120, 80, left = 0.07, top = 0.2, width = 0.9, height = 0.6)))
        val framed = GrayPicture(80, 160, IntArray(80 * 160) { val y = it / 80; if (y in 30 until 110) scene.at((it % 80 + 0.5) / 80, (y - 30 + 0.5) / 80).toInt().coerceIn(0, 255) else 250 })
        assertTrue(SamePhoto.matches(photo, framed))
        assertTrue(SamePhoto.matches(framed, photo))
    }

    @Test
    fun `other pictures do not match`() {
        val pictures = (1..12).map { Scene(it).draw(if (it % 2 == 0) 160 else 110, 120) }
        for (a in pictures) for (b in pictures) if (a !== b) assertFalse(SamePhoto.matches(a, b))
        assertFalse(SamePhoto.matches(pictures[0], GrayPicture(1, 1, intArrayOf(9))))
    }

    @Test
    fun `marks only results that show a copy`() = MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (val path = request.requestUrl!!.encodedPath) {
                "/3" -> MockResponse().setResponseCode(404)
                else -> MockResponse().setBody(path.drop(1))
            }
        }
        val pictures = mapOf("1" to Scene(1).draw(60, 60), "2" to Scene(2).draw(60, 60))
        val matches = listOf("https://t.example/1", "https://t.example/2", "https://t.example/3", "data:image/jpeg;base64,MQ==", "x:broken", null)
            .mapIndexed { i, thumbnail -> ImageMatch(ImageEngine.Yandex, "https://s$i.example/", "", thumbnail) }
        val marked = runBlocking { CopyFinder(ImageSearcher(Settings(), server.url("/"))) { pictures[String(it)] }.mark(Scene(1).draw(90, 90), matches) }
        assertEquals(listOf(true, false, false, true, false, false), marked.map { it.exact })
        assertEquals(matches.map { it.url }, marked.map { it.url })
    }
}
