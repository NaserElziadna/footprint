package io.github.naserelziadna.footprint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import io.github.naserelziadna.footprint.core.GrayPicture
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max

/** A picture ready to be searched: [preview] for the screen and the same thing as [jpeg] for uploading. */
class Picture(val preview: Bitmap, val jpeg: ByteArray)

private const val MAX_SIDE = 1600

/** Reads a picture, shrunk and re-encoded so that no location or camera data is left in it. Slow. */
@Throws(IOException::class)
fun decodePicture(bytes: ByteArray): Picture {
    val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decode(bytes) else decodeOld(bytes)
    // JPEG has no transparency: without this, transparent parts would turn black.
    val flat = Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
    Canvas(flat).apply {
        drawColor(Color.WHITE)
        drawBitmap(decoded, 0f, 0f, null)
    }
    val out = ByteArrayOutputStream()
    flat.compress(Bitmap.CompressFormat.JPEG, 90, out)
    return Picture(flat, out.toByteArray())
}

@RequiresApi(Build.VERSION_CODES.P)
private fun decode(bytes: ByteArray): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    val scale = MAX_SIDE.toDouble() / max(info.size.width, info.size.height)
    if (scale < 1) decoder.setTargetSize(
        (info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1),
    )
}

private fun decodeOld(bytes: ByteArray): Bitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (max(options.outWidth, options.outHeight) / options.inSampleSize > MAX_SIDE) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw IOException("Not a picture that Android can read")
}

/** A small grey version for comparing pictures, or null when this is not a picture. */
fun grayPicture(bytes: ByteArray): GrayPicture? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (max(options.outWidth, options.outHeight) / (options.inSampleSize * 2) >= GrayPicture.SIDE) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let(::grayPicture)
}

private fun grayPicture(picture: Bitmap): GrayPicture {
    val scale = minOf(1.0, GrayPicture.SIDE.toDouble() / max(picture.width, picture.height))
    val width = (picture.width * scale).toInt().coerceAtLeast(1)
    val height = (picture.height * scale).toInt().coerceAtLeast(1)
    val pixels = IntArray(width * height)
    Bitmap.createScaledBitmap(picture, width, height, true).getPixels(pixels, 0, width, 0, 0, width, height)
    return GrayPicture(width, height, IntArray(pixels.size) {
        val c = pixels[it]
        val gray = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        255 - (255 - gray) * Color.alpha(c) / 255 // transparent parts count as white
    })
}

/** Where the camera app puts a photo taken for a search. Each photo replaces the one before. */
fun Context.cameraFile(): Uri {
    val file = File(cacheDir, "camera/photo.jpg")
    file.parentFile?.mkdirs()
    return FileProvider.getUriForFile(this, "$packageName.files", file)
}
