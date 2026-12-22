package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException
import java.util.Base64
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The brightness (0-255) of a small version of a picture, row by row. About [SIDE] pixels on the longer side is enough. */
class GrayPicture(val width: Int, val height: Int, pixels: IntArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height)
    }

    /** sums[y][x] is the total of everything above and to the left, so any rectangle can be averaged in one step. */
    private val sums = Array(height + 1) { IntArray(width + 1) }.also { sums ->
        for (y in 0 until height) {
            var row = 0
            for (x in 0 until width) {
                row += pixels[y * width + x]
                sums[y + 1][x + 1] = sums[y][x + 1] + row
            }
        }
    }

    /** Whether each cell of a grid laid over a part of the picture is darker than the cell to its right. */
    internal fun pattern(left: Double, top: Double, w: Double, h: Double): BooleanArray {
        val out = BooleanArray(GRID * GRID)
        for (row in 0 until GRID) {
            val y0 = (top + h * row / GRID).roundToInt().coerceIn(0, height - 1)
            val y1 = (top + h * (row + 1) / GRID).roundToInt().coerceIn(y0 + 1, height)
            var before = 0.0
            for (column in 0..GRID) {
                val x0 = (left + w * column / (GRID + 1)).roundToInt().coerceIn(0, width - 1)
                val x1 = (left + w * (column + 1) / (GRID + 1)).roundToInt().coerceIn(x0 + 1, width)
                val mean = (sums[y1][x1] - sums[y0][x1] - sums[y1][x0] + sums[y0][x0]).toDouble() / ((x1 - x0) * (y1 - y0))
                if (column > 0) out[row * GRID + column - 1] = before < mean
                before = mean
            }
        }
        return out
    }

    internal val whole by lazy { pattern(0.0, 0.0, width.toDouble(), height.toDouble()) }

    companion object {
        const val SIDE = 160
        internal const val GRID = 16
    }
}

/**
 * Tells whether two files show the same photo, also when one was resized, recompressed, cropped or put in a screenshot.
 * It compares the layout of light and dark over the whole picture. Two different photos of one person do not match.
 */
object SamePhoto {
    /** Of 256 cells. Copies differ in up to about 34, other pictures in 80 or more. */
    private const val LIMIT = 34

    /** A rough look at a copy already differs in fewer cells than this. */
    private const val PROMISING = 90

    fun matches(a: GrayPicture, b: GrayPicture) = difference(a, b) <= LIMIT

    internal fun difference(a: GrayPicture, b: GrayPicture): Int {
        val direct = count(a.whole, b.whole)
        return if (direct <= LIMIT / 2) direct else min(direct, min(partOf(a, b), partOf(b, a)))
    }

    private class Spot(val difference: Int, val left: Double, val top: Double, val width: Double)

    /** The smallest difference between [small] and any part of [large] that has the same shape: a rough look, then a close one. */
    private fun partOf(large: GrayPicture, small: GrayPicture): Int {
        val shape = small.width.toDouble() / small.height
        val fullWidth = min(large.width.toDouble(), large.height * shape)
        fun look(left: Double, top: Double, w: Double): Spot? {
            val h = w / shape
            if (w < 1 || h < 1 || left < 0 || top < 0 || left + w > large.width + 0.01 || top + h > large.height + 0.01) return null
            return Spot(count(large.pattern(left, top, w, h), small.whole), left, top, w)
        }

        val spots = ArrayList<Spot>()
        var w = fullWidth
        while (w >= fullWidth * 0.4) {
            val step = max(1.0, min(w, w / shape) / 12)
            var top = 0.0
            while (top <= large.height - w / shape + 0.01) {
                var left = 0.0
                while (left <= large.width - w + 0.01) {
                    look(left, top, w)?.let(spots::add)
                    left += step
                }
                top += step
            }
            w *= 0.9
        }
        spots.sortBy { it.difference }
        return spots.take(3).minOfOrNull(fun(start: Spot): Int {
            var best = start
            if (best.difference > PROMISING) return best.difference
            var step = min(best.width, best.width / shape) / 24
            repeat(4) {
                val from = best
                for (dw in -1..1) for (dx in -1..1) for (dy in -1..1) {
                    look(from.left + dx * step, from.top + dy * step, from.width + dw * step)?.let { if (it.difference < best.difference) best = it }
                }
                if (best === from) step /= 2
            }
            return best.difference
        }) ?: Int.MAX_VALUE
    }

    private fun count(a: BooleanArray, b: BooleanArray) = a.indices.count { a[it] != b[it] }
}

/** Checks which search results really show a copy of a photo and not merely a similar picture. */
class CopyFinder(private val searcher: ImageSearcher, private val decode: (ByteArray) -> GrayPicture?) {
    /** Returns [matches] with [ImageMatch.exact] set on every copy. */
    suspend fun mark(photo: GrayPicture, matches: List<ImageMatch>): List<ImageMatch> = coroutineScope {
        val limit = Semaphore(8)
        matches.map { match ->
            async(Dispatchers.Default) {
                val thumbnail = match.thumbnail
                if (match.exact || thumbnail == null) return@async match
                val seen = limit.withPermit {
                    try {
                        decode(read(thumbnail))
                    } catch (_: IOException) {
                        null
                    } catch (_: IllegalArgumentException) { // not a link that can be loaded
                        null
                    }
                }
                ensureActive()
                if (seen != null && SamePhoto.matches(photo, seen)) match.copy(exact = true) else match
            }
        }.awaitAll()
    }

    private suspend fun read(url: String): ByteArray =
        if (url.startsWith("data:")) Base64.getMimeDecoder().decode(url.substringAfter(',')) else searcher.download(url)
}
