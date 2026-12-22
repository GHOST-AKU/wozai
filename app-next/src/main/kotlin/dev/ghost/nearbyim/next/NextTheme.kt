package dev.ghost.nearbyim.next

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.ghost.nearbyim.R

// Large fills can preserve a support color exactly, even when text on the page
// needs a darker or lighter primary tone. Never use this to branch the UI.
private val LocalSupportColor = staticCompositionLocalOf<Color?> { null }

internal val accentFill: Color
    @Composable get() = LocalSupportColor.current ?: MaterialTheme.colorScheme.primary

internal fun Color.contrastingInk() = if (luminance() > .179f) Color.Black else Color.White

@Composable
internal fun sendButtonColors() = IconButtonDefaults.filledIconButtonColors(
    containerColor = accentFill, contentColor = accentFill.contrastingInk())

@Composable
internal fun attachmentButtonColors(outgoing: Boolean): ButtonColors {
    val ink = if (outgoing) LocalContentColor.current else MaterialTheme.colorScheme.primary
    return ButtonDefaults.textButtonColors(contentColor = ink, disabledContentColor = ink.copy(alpha = .5f))
}

internal enum class NextAccent(@get:StringRes val label: Int, val ink: Long, val pastel: Long,
                               val companionInk: Long, val companionPastel: Long,
                               val supportColor: Color? = null) {
    PURPLE(R.string.next_accent_purple, 0xFF6148A0, 0xFFCEBDFF, 0xFF8A4866, 0xFFFFB0CF),
    BLUE(R.string.next_accent_blue, 0xFF315BA2, 0xFFA9C7FF, 0xFF00696A, 0xFF80D5D5),
    TEAL(R.string.next_accent_teal, 0xFF006A60, 0xFF76D9C7, 0xFF425D91, 0xFFB1C8FF),
    GREEN(R.string.next_accent_green, 0xFF466525, 0xFFACD68B, 0xFF006875, 0xFF80D4E2),
    ORANGE(R.string.next_accent_orange, 0xFF934916, 0xFFFFB68A, 0xFF6B5F10, 0xFFD9CC78),
    MIKU(R.string.next_accent_miku, 0xFF39C5BB),
    RIN(R.string.next_accent_rin, 0xFFFFA500),
    LEN(R.string.next_accent_len, 0xFFFFE211),
    LUKA(R.string.next_accent_luka, 0xFFFFC0CB),
    KAITO(R.string.next_accent_kaito, 0xFF0000FF),
    MEIKO(R.string.next_accent_meiko, 0xFFD80000),
    TIANYI(R.string.next_accent_tianyi, 0xFF66CCFF),
    YANHE(R.string.next_accent_yanhe, 0xFF00FFCC),
    LING(R.string.next_accent_ling, 0xFFEE0000),
    LONGYA(R.string.next_accent_longya, 0xFF006666),
    MOKE(R.string.next_accent_moke, 0xFF0080FF),
    MOXIAN(R.string.next_accent_moxian, 0xFFFFFF00),
    ROSE(R.string.next_accent_rose, 0xFF934062, 0xFFFFB1CA, 0xFF6D528F, 0xFFD8BBFF);

    // Fan support colors (https://blog.csdn.net/weixin_43420420/article/details/117324316).
    // Keep the exact RGB for swatches and icons. Derive readable foreground tones separately.
    constructor(@StringRes label: Int, rgb: Long) : this(label, rgb, rgb, rgb, rgb, Color(rgb))


    fun vivid(dark: Boolean): Color = when (this) {
        PURPLE -> if (dark) Color(0xFFB58AFF) else Color(0xFF7341DD)
        BLUE -> if (dark) Color(0xFF65B6FF) else Color(0xFF005BEA)
        TEAL -> if (dark) Color(0xFF39D9C5) else Color(0xFF007568)
        GREEN -> if (dark) Color(0xFF64DA80) else Color(0xFF147840)
        ORANGE -> if (dark) Color(0xFFFFA24D) else Color(0xFFC24600)
        ROSE -> if (dark) Color(0xFFFF80BB) else Color(0xFFD20064)
        else -> Color(ink)
    }

    companion object {
        fun vividEnabled(context: Context) =
            context.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("vividAccent", false)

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

private fun readableTone(color: Color, dark: Boolean): Color {
    val target = if (dark) Color.White else Color.Black
    for (step in 0..20) {
        val tone = lerp(color, target, step / 20f)
        if (if (dark) tone.luminance() >= .28f else tone.luminance() <= .135f) return tone
    }
    return target
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun nextColors(dark: Boolean, accent: NextAccent, vivid: Boolean = false): ColorScheme {
    val base = if (dark) darkColorScheme() else expressiveLightColorScheme()
    if (vivid) {
        val paper = if (dark) Color.Black else Color.White
        val text = if (dark) Color(0xFFF7F7FA) else Color(0xFF19191C)
        val muted = if (dark) Color(0xFFACACB4) else Color(0xFF65656E)
        val inset = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
        val primary = accent.supportColor?.let { readableTone(it, dark) } ?: accent.vivid(dark)
        val onAccent = if (dark) Color.Black else Color.White
        fun gray(amount: Float): Color {
            val level = if (dark) amount else 1f - amount
            return Color(level, level, level)
        }
        val container = gray(if (dark) .16f else .08f)
        return base.copy(
            background = paper, surface = paper, onBackground = text, onSurface = text, surfaceTint = paper,
            surfaceContainerLowest = paper, surfaceContainerLow = if (dark) Color(0xFF101012) else Color(0xFFFAFAFC), surfaceContainer = inset,
            surfaceContainerHigh = if (dark) Color(0xFF242426) else Color(0xFFEFEFF3), surfaceContainerHighest = if (dark) Color(0xFF333336) else Color(0xFFE6E6EB),
            surfaceVariant = inset, onSurfaceVariant = muted,
            surfaceBright = if (dark) gray(.25f) else paper, surfaceDim = if (dark) paper else gray(.21f),
            inverseSurface = text, inverseOnSurface = paper, inversePrimary = accent.supportColor?.let { readableTone(it, !dark) } ?: accent.vivid(!dark),
            outline = gray(.54f), outlineVariant = if (dark) Color(0xFF39393D) else Color(0xFFDADADF),
            primary = primary, onPrimary = onAccent, primaryContainer = container, onPrimaryContainer = text,
            secondary = primary, onSecondary = onAccent, secondaryContainer = if (dark) Color(0xFF303034) else Color(0xFFE9E9EE), onSecondaryContainer = text,
            tertiary = primary, onTertiary = onAccent, tertiaryContainer = gray(.28f), onTertiaryContainer = text,
        )
    }
    val ink = accent.supportColor?.let { readableTone(it, false) } ?: Color(accent.ink)
    val pastel = accent.supportColor?.let { readableTone(it, true) } ?: Color(accent.pastel)
    val primary = if (dark) pastel else ink
    val tertiary = if (accent.supportColor != null) primary else Color(if (dark) accent.companionPastel else accent.companionInk)
    val paper = if (dark) Color(0xFF101013) else Color.White
    val text = if (dark) Color(0xFFF5F3FA) else Color(0xFF1B1920)
    fun tint(amount: Float) = lerp(paper, accent.supportColor ?: primary, amount)
    val surface = tint(if (dark) .025f else .036f)
    val fill = if (accent.supportColor != null) tint(if (dark) .28f else .36f) else if (dark) lerp(paper, ink, .78f) else lerp(paper, pastel, .48f)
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
                       dynamic: Boolean = NextAccent.dynamic(LocalContext.current),
                       vivid: Boolean = NextAccent.vividEnabled(LocalContext.current), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = remember(context, accent, dark, dynamic, vivid) {
        if (dynamic && Build.VERSION.SDK_INT >= 31) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else nextColors(dark, accent, vivid)
    }
    CompositionLocalProvider(LocalSupportColor provides accent.supportColor.takeUnless { dynamic }) {
        MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(),
            typography = appType, content = content)
    }
}
