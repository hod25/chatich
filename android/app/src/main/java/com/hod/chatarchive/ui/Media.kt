package com.hod.chatarchive.ui

import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.hod.chatarchive.Chat
import com.hod.chatarchive.Msg
import com.hod.chatarchive.Texts
import com.hod.chatarchive.VoicePlayer
import com.hod.chatarchive.app
import com.hod.chatarchive.tr

/** Pictures and videos on the whole screen, with a swipe between them. */
@Composable
fun MediaPage(home: Home, screen: MediaScreen) {
    val activity = mainActivity
    val context = LocalContext.current
    val files = rememberFiles()
    val pager = rememberPagerState(screen.start) { screen.items.size }
    var bars by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { activity.app.player.pause() }
    DarkBars()
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { screen.items[it].id }) { page ->
                val m = screen.items[page]
                if (m.type == "image") Zoomable(context.app.archive.mediaUrl(m.path!!), pager.currentPage == page, { zoomed = it }) { bars = !bars }
                else Video(m, pager.settledPage == page) { bars = it }
            }
            val m = screen.items[pager.currentPage]
            AnimatedVisibility(bars, Modifier.align(Alignment.TopCenter), fadeIn(), fadeOut()) {
                Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .45f)).statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(home::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("חזרה", "Back")) }
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(if (m.mine) Texts["common.you"] else m.sender.ifBlank { Texts.kind(m.type) }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${Texts.day(m.ts)}, ${Texts.time(m.ts)}", color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton({ files.save(m) }) { Icon(Icons.Outlined.SaveAlt, tr("שמירה בטלפון", "Save to phone")) }
                    IconButton({ files.share(m) }) { Icon(Icons.Outlined.Share, tr("שיתוף", "Share")) }
                }
            }
            if (m.text.isNotBlank() && m.type == "image") AnimatedVisibility(bars, Modifier.align(Alignment.BottomCenter), fadeIn(), fadeOut()) {
                Text(m.text, Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .5f)).navigationBarsPadding().padding(20.dp, 14.dp), maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            if (files.busy) CircularProgressIndicator(Modifier.align(Alignment.Center), Color.White)
        }
    }
}

/** White signs on the phone's own bars while the screen behind them is black. */
@Composable
private fun DarkBars() {
    val activity = mainActivity
    val dark = wa.dark
    DisposableEffect(Unit) {
        val look = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        look.isAppearanceLightStatusBars = false
        look.isAppearanceLightNavigationBars = false
        onDispose {
            look.isAppearanceLightStatusBars = !dark
            look.isAppearanceLightNavigationBars = !dark
        }
    }
}

/** The picture of a person or a group on the whole screen. */
@Composable
fun PhotoPage(home: Home, chat: Chat) {
    DarkBars()
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Zoomable(LocalContext.current.app.archive.avatarUrl(chat), true, {}) {}
            Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .45f)).statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(home::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("חזרה", "Back")) }
                Text(chat.name, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Zoomable(picture: String, shown: Boolean, zoomed: (Boolean) -> Unit, tap: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(shown) {
        if (!shown) {
            scale = 1f
            shift = Offset.Zero
        } else zoomed(scale > 1f)
    }
    fun apply(to: Float, around: Offset, pan: Offset, size: IntSize) {
        val next = to.coerceIn(1f, 6f)
        val middle = Offset(size.width / 2f, size.height / 2f)
        // Keeps the point between the fingers in its place.
        val moved = (shift - (around - middle)) * (next / scale) + (around - middle) + pan
        val x = size.width * (next - 1) / 2
        val y = size.height * (next - 1) / 2
        scale = next
        shift = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
        zoomed(next > 1f)
    }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { apply(if (scale > 1f) 1f else 2.5f, it, Offset.Zero, size) }, onTap = { tap() }) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        // One finger on a picture that is not enlarged belongs to the pager.
                        if (fingers > 1 || scale > 1f && fingers == 1) {
                            apply(scale * event.calculateZoom(), event.calculateCentroid().takeIf { it != Offset.Unspecified } ?: Offset.Zero, event.calculatePan(), size)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        Alignment.Center,
    ) {
        AsyncImage(
            picture, Texts["media.photo"],
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = shift.x
                translationY = shift.y
            },
            onSuccess = { loading = false }, onError = { loading = false; failed = true }, contentScale = ContentScale.Fit,
        )
        if (loading) CircularProgressIndicator(color = Color.White)
        if (failed) Missing(tr("התמונה לא נטענה", "The photo did not load"))
    }
}

@Composable
private fun Missing(text: String) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(Icons.Outlined.BrokenImage, null)
    Text(text, Modifier.padding(top = 8.dp))
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun Video(msg: Msg, shown: Boolean, bars: (Boolean) -> Unit) {
    if (!shown) return Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Color.White) }
    val context = LocalContext.current
    val activity = mainActivity
    var failed by remember { mutableStateOf(false) }
    val player = remember {
        VoicePlayer.newPlayer(context).apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { failed = true }
            })
            setMediaItem(MediaItem.fromUri(context.app.archive.mediaUrl(msg.path!!)))
            if (msg.type == "gif") {
                repeatMode = Player.REPEAT_MODE_ALL
                volume = 0f
            }
            prepare()
            play()
        }
    }
    DisposableEffect(Unit) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) player.pause() }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            player.release()
        }
    }
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        if (failed) Missing(tr("הסרטון לא נטען", "The video did not load"))
        else AndroidView({
            PlayerView(it).apply {
                this.player = player
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                layoutDirection = android.view.View.LAYOUT_DIRECTION_LTR
                useController = msg.type != "gif"
                keepScreenOn = true
                setShowNextButton(false)
                setShowPreviousButton(false)
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> bars(v == android.view.View.VISIBLE) })
                // Shown once at the start, so that the bar above disappears together with it.
                if (useController) showController()
            }
        }, Modifier.fillMaxSize().navigationBarsPadding())
    }
}
