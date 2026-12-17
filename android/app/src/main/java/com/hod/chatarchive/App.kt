package com.hod.chatarchive

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import okhttp3.Call
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    val archive by lazy { Archive(this) }
    val player by lazy { VoicePlayer(this) }

    private val frames by lazy { File(cacheDir, "frames") }

    override fun onCreate() {
        super.onCreate()
        Texts.init(this)
        File(cacheDir, "shared").deleteRecursively()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Texts.init(this) // the phone may have switched to another language
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { Call.Factory { archive.http.newCall(it) } }))
            add(VideoFrameKeyer())
            add(VideoFrameFetcher.Factory({ archive.http }, frames))
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(512L * 1024 * 1024).build() }
        .crossfade(150).build()

    /** Forgets everything that came from the server. */
    fun forget() {
        player.stop()
        archive.signOut()
        SingletonImageLoader.get(this).run {
            memoryCache?.clear()
            diskCache?.clear()
        }
        frames.deleteRecursively()
        File(cacheDir, "shared").deleteRecursively()
    }
}

val Context.app: App get() = applicationContext as App
