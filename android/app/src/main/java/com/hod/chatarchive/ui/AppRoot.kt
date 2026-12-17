package com.hod.chatarchive.ui

import com.hod.chatarchive.Texts
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hod.chatarchive.MainActivity
import com.hod.chatarchive.tr

val mainActivity: MainActivity @Composable get() = LocalContext.current as MainActivity

@Composable
fun AppRoot(home: Home) = AppTheme {
    val context = LocalContext.current
    val links = remember { SafeLinks(context) }
    CompositionLocalProvider(LocalUriHandler provides links) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            !home.signedIn -> LoginScreen(home)
            home.locked -> LockScreen(home)
            else -> Screens(home)
        }
    } }
}

@Composable
private fun Screens(home: Home) {
    val holder = rememberSaveableStateHolder()
    BackHandler(home.stack.size > 1) { home.back() }
    BackHandler(home.stack.size == 1 && home.tab != 0) { home.tab = 0 }
    val depths = remember { HashMap<Screen, Int>() }
    home.stack.forEachIndexed { i, s -> depths[s] = i }
    val side = if (Texts.hebrew) -1 else 1
    AnimatedContent(
        home.stack.last(),
        transitionSpec = {
            val deeper = (depths[targetState] ?: 0) >= (depths[initialState] ?: 0)
            if (listOf(targetState, initialState).any { it is MediaScreen || it is PhotoScreen }) fadeIn(tween(180)) togetherWith fadeOut(tween(180))
            // A new screen comes in from the end of the line: the left in Hebrew, the right in English.
            else if (deeper) (slideInHorizontally(tween(260)) { side * it / 4 } + fadeIn(tween(200))) togetherWith fadeOut(tween(120))
            else fadeIn(tween(200)) togetherWith (slideOutHorizontally(tween(220)) { side * it / 4 } + fadeOut(tween(160)))
        },
        label = "screen",
    ) { screen ->
        holder.SaveableStateProvider(System.identityHashCode(screen)) {
            when (screen) {
                MainScreen -> MainTabs(home)
                ArchivedScreen -> FolderScreen(home, tr("ארכיון", "Archived"), tr("אין צ'אטים בארכיון", "No archived chats")) { it.archived && !it.locked }
                LockedScreen -> FolderScreen(home, tr("צ'אטים נעולים", "Locked chats"), tr("אין צ'אטים נעולים", "No locked chats")) { it.locked }
                SettingsScreen -> SettingsPage(home)
                SearchScreen -> SearchPage(home)
                RestoreScreen -> RestorePage(home)
                is ConversationScreen -> ConversationPage(home, screen.state)
                is InfoScreen -> InfoPage(home, screen.chat)
                is GalleryScreen -> GalleryPage(home, screen.chat)
                is PhotoScreen -> PhotoPage(home, screen.chat)
                is MediaScreen -> MediaPage(home, screen)
            }
        }
    }
}

@Composable
private fun LockScreen(home: Home) {
    val activity = mainActivity
    fun ask() = activity.unlock(tr("פתיחת Chatich", "Open Chatich")) { if (it) home.unlocked() }
    LaunchedEffect(Unit) { ask() }
    Empty(Icons.Outlined.Lock, tr("הארכיון נעול", "The archive is locked"), tr("פותחים עם טביעת אצבע או קוד הטלפון.", "Open it with your fingerprint or the phone's code."), tr("פתיחה", "Open")) { ask() }
}

/** An icon, what happened, and what can be done about it. */
@Composable
fun Empty(icon: ImageVector, title: String, text: String? = null, action: String? = null, run: () -> Unit = {}) {
    Box(Modifier.fillMaxSize().padding(40.dp), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(56.dp), MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (text != null) {
                Spacer(Modifier.height(8.dp))
                Text(text, color = wa.dim, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            }
            if (action != null) {
                Spacer(Modifier.height(24.dp))
                Button(run) { Text(action) }
            }
        }
    }
}
