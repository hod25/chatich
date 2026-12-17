package com.hod.chatarchive.ui

import com.hod.chatarchive.Texts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection

/** Colours that Material has no role for. */
@Immutable
class Wa(
    val dark: Boolean, val wallpaper: Color, val doodle: Color, val incoming: Color, val outgoing: Color, val dim: Color,
    val link: Color, val chip: Color, val shade: Color, val unread: Color, val names: List<Color>,
)

private val light = Wa(
    false, Color(0xFFF3F1FA), Color(0x0D54656F), Color.White, Color(0xFFE7E3FF), Color(0xFF5B6B74), Color(0xFF027EB5),
    Color(0xFFFFFFFF), Color(0x0F000000), Color(0xFF5B4BD6),
    listOf(0xFFC2185B, 0xFF00796B, 0xFF6A1B9A, 0xFFB45309, 0xFF1565C0, 0xFF2E7D32, 0xFFAD1457, 0xFF4527A0, 0xFFBF360C, 0xFF00695C).map { Color(it) },
)
private val dark = Wa(
    true, Color(0xFF121119), Color(0x0DE9EDEF), Color(0xFF292736), Color(0xFF3D3379), Color(0xFF9AA8B0), Color(0xFF53BDEB),
    Color(0xFF211F2C), Color(0x1FFFFFFF), Color(0xFFB3A8FF),
    listOf(0xFFFF8AB4, 0xFF4DD0C1, 0xFFCE93D8, 0xFFFFB74D, 0xFF82B1FF, 0xFF81C784, 0xFFF48FB1, 0xFFB39DDB, 0xFFFF9E80, 0xFF80CBC4).map { Color(it) },
)

private val lightScheme = lightColorScheme(
    primary = Color(0xFF5B4BD6), onPrimary = Color.White, primaryContainer = Color(0xFFE7E3FF), onPrimaryContainer = Color(0xFF2E2378),
    secondaryContainer = Color(0xFFE7E3FF), onSecondaryContainer = Color(0xFF2E2378),
    background = Color.White, onBackground = Color(0xFF1B1A24), surface = Color.White, onSurface = Color(0xFF1B1A24),
    surfaceVariant = Color(0xFFF0F2F5), onSurfaceVariant = Color(0xFF54656F), surfaceContainer = Color.White,
    surfaceContainerLow = Color.White, surfaceContainerHigh = Color(0xFFF0F2F5), surfaceContainerHighest = Color(0xFFF0F2F5),
    outline = Color(0xFF8696A0), outlineVariant = Color(0xFFE9EDEF), error = Color(0xFFB3261E),
)
private val darkScheme = darkColorScheme(
    primary = Color(0xFFB3A8FF), onPrimary = Color(0xFF121119), primaryContainer = Color(0xFF362D6E), onPrimaryContainer = Color(0xFFE7E3FF),
    secondaryContainer = Color(0xFF362D6E), onSecondaryContainer = Color(0xFFE7E3FF),
    background = Color(0xFF121119), onBackground = Color(0xFFE9EDEF), surface = Color(0xFF121119), onSurface = Color(0xFFE9EDEF),
    surfaceVariant = Color(0xFF292736), onSurfaceVariant = Color(0xFFA8B3B9), surfaceContainer = Color(0xFF1B1A24),
    surfaceContainerLow = Color(0xFF1B1A24), surfaceContainerHigh = Color(0xFF292736), surfaceContainerHighest = Color(0xFF292736),
    outline = Color(0xFF8696A0), outlineVariant = Color(0xFF292736), error = Color(0xFFFF8A80),
)

private val LocalWa = staticCompositionLocalOf { light }
val wa: Wa @Composable get() = LocalWa.current

/** Follows the phone's light or dark mode. Laid out in the direction of the app's language. */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    // Each text takes its direction from its own first letters, but all of them keep to the side where the app's language starts.
    fun TextStyle.byContent() = copy(
        textDirection = if (Texts.hebrew) TextDirection.ContentOrRtl else TextDirection.ContentOrLtr,
        textAlign = if (Texts.hebrew) TextAlign.Right else TextAlign.Left,
    )
    val t = Typography()
    val typography = Typography(
        t.displayLarge.byContent(), t.displayMedium.byContent(), t.displaySmall.byContent(), t.headlineLarge.byContent(),
        t.headlineMedium.byContent(), t.headlineSmall.byContent(), t.titleLarge.byContent(), t.titleMedium.byContent(),
        t.titleSmall.byContent(), t.bodyLarge.byContent(), t.bodyMedium.byContent(), t.bodySmall.byContent(),
        t.labelLarge.byContent(), t.labelMedium.byContent(), t.labelSmall.byContent(),
    )
    MaterialTheme(if (isDark) darkScheme else lightScheme, typography = typography) {
        CompositionLocalProvider(LocalWa provides if (isDark) dark else light, LocalLayoutDirection provides if (Texts.hebrew) LayoutDirection.Rtl else LayoutDirection.Ltr, content = content)
    }
}
