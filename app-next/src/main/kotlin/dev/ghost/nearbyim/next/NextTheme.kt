package dev.ghost.nearbyim.next

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.ghost.nearbyim.R

internal enum class NextAccent(@get:StringRes val label: Int, val ink: Long, val pastel: Long,
                               val companionInk: Long, val companionPastel: Long) {
    PURPLE(R.string.next_accent_purple, 0xFF6148A0, 0xFFCEBDFF, 0xFF8A4866, 0xFFFFB0CF),
    BLUE(R.string.next_accent_blue, 0xFF315BA2, 0xFFA9C7FF, 0xFF00696A, 0xFF80D5D5),
    TEAL(R.string.next_accent_teal, 0xFF006A60, 0xFF76D9C7, 0xFF425D91, 0xFFB1C8FF),
    GREEN(R.string.next_accent_green, 0xFF466525, 0xFFACD68B, 0xFF006875, 0xFF80D4E2),
    ORANGE(R.string.next_accent_orange, 0xFF934916, 0xFFFFB68A, 0xFF6B5F10, 0xFFD9CC78),
    ROSE(R.string.next_accent_rose, 0xFF934062, 0xFFFFB1CA, 0xFF6D528F, 0xFFD8BBFF);

    companion object {
        fun read(context: Context): NextAccent {
            val value = context.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("nextAccent", null)
            return entries.firstOrNull { it.name == value } ?: PURPLE
        }

        fun dynamic(context: Context): Boolean {
            val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
            return Build.VERSION.SDK_INT >= 31 &&
                prefs.getBoolean("nextDynamicColor", prefs.getString("nextAccent", null) == "WALLPAPER")
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun nextColors(dark: Boolean, accent: NextAccent): ColorScheme {
    val base = if (dark) darkColorScheme() else expressiveLightColorScheme()
    val ink = Color(accent.ink)
    val pastel = Color(accent.pastel)
    val primary = if (dark) pastel else ink
    val tertiary = Color(if (dark) accent.companionPastel else accent.companionInk)
    val paper = if (dark) Color(0xFF101013) else Color.White
    val text = if (dark) Color(0xFFF5F3FA) else Color(0xFF1B1920)
    fun tint(amount: Float) = lerp(paper, primary, amount)
    val surface = tint(if (dark) .025f else .036f)
    val fill = if (dark) lerp(paper, ink, .78f) else lerp(paper, pastel, .48f)
    val onAccent = if (dark) Color(0xFF17151D) else Color.White
    val secondary = lerp(primary, if (dark) Color.LightGray else Color.DarkGray, .52f)
    return base.copy(
        background = surface, onBackground = text, surface = surface, onSurface = text,
        surfaceTint = primary, surfaceVariant = tint(.16f), onSurfaceVariant = lerp(text, primary, .24f),
        surfaceContainerLowest = if (dark) Color(0xFF0C0B0E) else Color.White,
        surfaceContainerLow = tint(.065f), surfaceContainer = tint(.095f),
        surfaceContainerHigh = tint(.135f), surfaceContainerHighest = tint(.18f),
        surfaceBright = if (dark) tint(.21f) else surface, surfaceDim = if (dark) surface else tint(.22f),
        outline = lerp(text, paper, .38f), outlineVariant = tint(.31f),
        primary = primary, onPrimary = onAccent, primaryContainer = fill, onPrimaryContainer = text,
        inversePrimary = if (dark) ink else pastel, inverseSurface = text, inverseOnSurface = paper,
        secondary = secondary, onSecondary = onAccent, secondaryContainer = tint(.22f), onSecondaryContainer = text,
        tertiary = tertiary, onTertiary = onAccent, tertiaryContainer = lerp(paper, tertiary, .24f),
        onTertiaryContainer = text,
    )
}

private val appType = Typography().let { type ->
    type.copy(
        headlineLarge = type.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-.6).sp),
        headlineSmall = type.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-.25).sp),
        titleLarge = type.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = type.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = type.bodyLarge.copy(lineHeight = 25.sp, letterSpacing = .15.sp),
        bodyMedium = type.bodyMedium.copy(lineHeight = 21.sp),
        labelLarge = type.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun NextTheme(accent: NextAccent = NextAccent.PURPLE,
                       dynamic: Boolean = NextAccent.dynamic(LocalContext.current), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = remember(context, accent, dark, dynamic) {
        if (dynamic && Build.VERSION.SDK_INT >= 31) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else nextColors(dark, accent)
    }
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(),
        typography = appType, content = content)
}
