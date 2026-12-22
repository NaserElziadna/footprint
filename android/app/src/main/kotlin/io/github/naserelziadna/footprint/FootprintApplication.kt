package io.github.naserelziadna.footprint

import android.app.Application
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
