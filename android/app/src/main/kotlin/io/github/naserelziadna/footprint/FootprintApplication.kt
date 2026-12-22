package io.github.naserelziadna.footprint

import android.app.Application
import android.icu.text.Transliterator
import android.os.Build
import io.github.naserelziadna.footprint.core.Romanizer
import android.content.Context
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.github.naserelziadna.footprint.core.pictureClient
import okhttp3.Call
import okhttp3.OkHttpClient

class FootprintApplication : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        AppLog.start(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val latin by lazy { Transliterator.getInstance("Any-Latin; Latin-ASCII") } // slow to make, rarely needed
            Romanizer.fallback = { latin.transliterate(it) }
        }
    }

    /** Lives as long as the process, so a search survives the activity being recreated or closed. */
    val state by lazy { AppState(this) }

    /** Loads thumbnails, through the proxy that is set at that moment. */
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        var current: Pair<String, OkHttpClient>? = null
        val calls = Call.Factory { request ->
            val settings = state.settings.value
            val client = synchronized(this) {
                current?.takeIf { it.first == settings.proxy }?.second ?: pictureClient(settings).also { current = settings.proxy to it }
            }
            client.newCall(request)
        }
        return ImageLoader.Builder(context).components { add(OkHttpNetworkFetcherFactory(calls)) }.crossfade(true)
            .eventListener(object : EventListener() {
                override fun onError(request: ImageRequest, result: ErrorResult) = AppLog.w("thumbnail failed: ${result.throwable}")
            })
            .build()
    }
}

val Context.appState: AppState get() = (applicationContext as FootprintApplication).state
