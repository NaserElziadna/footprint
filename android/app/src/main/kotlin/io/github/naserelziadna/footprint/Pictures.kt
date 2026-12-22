package io.github.naserelziadna.footprint

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max

/** A picture ready to be searched: [preview] for the screen and the same thing as [jpeg] for uploading. */
class Picture(val preview: Bitmap, val jpeg: ByteArray)

private const val MAX_SIDE = 1600

/** Loads a picture, shrunk and re-encoded so that no location or camera data is left in it. Slow. */
@Throws(IOException::class)
fun ContentResolver.loadPicture(uri: Uri): Picture {
    val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decode(uri) else decodeOld(uri)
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

@androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
private fun ContentResolver.decode(uri: Uri): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(this, uri)) { decoder, info, _ ->
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    val scale = MAX_SIDE.toDouble() / max(info.size.width, info.size.height)
    if (scale < 1) decoder.setTargetSize(
        (info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1),
    )
}

private fun ContentResolver.decodeOld(uri: Uri): Bitmap {
    fun read(options: BitmapFactory.Options) = openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    read(options)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (max(options.outWidth, options.outHeight) / options.inSampleSize > MAX_SIDE) options.inSampleSize *= 2
    return read(options) ?: throw IOException("Not a picture that Android can read")
}
