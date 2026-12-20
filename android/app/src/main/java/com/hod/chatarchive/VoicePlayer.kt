package com.hod.chatarchive

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/** Plays one voice message at a time, also while its chat is scrolled away. Main thread only. */
class VoicePlayer(private val context: Context) {
    var current by mutableStateOf<String?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0)
        private set
    var duration by mutableLongStateOf(0)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    private var player: ExoPlayer? = null

    private fun create() = newPlayer(context).apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
        setHandleAudioBecomingNoisy(true)
        addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) this@VoicePlayer.duration = this@apply.duration.coerceAtLeast(0)
                if (state == Player.STATE_ENDED) {
                    pause()
                    seekTo(0)
                    position = 0
                }
            }
            override fun onPlayerError(error: PlaybackException) { failed = true }
        })
    }

    fun toggle(id: String, url: String) {
        val p = player ?: create().also { player = it }
        if (current == id && !failed) {
            if (p.isPlaying) p.pause() else p.play()
            return
        }
        current = id
        failed = false
        position = 0
        duration = 0
        p.setMediaItem(MediaItem.fromUri(url))
        p.setPlaybackSpeed(speed)
        p.prepare()
        p.play()
    }

    fun seek(fraction: Float) {
        val p = player ?: return
        if (duration <= 0) return
        p.seekTo((fraction.coerceIn(0f, 1f) * duration).toLong())
        position = p.currentPosition
    }

    fun nextSpeed() {
        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        player?.setPlaybackSpeed(speed)
    }

    /** Called every frame or so while something plays. */
    fun tick() { player?.let { position = it.currentPosition } }

    fun pause() { player?.pause() }

    fun stop() {
        player?.release()
        player = null
        current = null
        playing = false
        position = 0
    }

    companion object {
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun newPlayer(context: Context): ExoPlayer = ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                // Files on the phone open directly; the rest come from the server.
                DefaultMediaSourceFactory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory { context.app.archive.http.newCall(it) }))
            ).build()
    }
}
