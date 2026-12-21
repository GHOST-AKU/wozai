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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.ghost.nearbyim.R

internal val LocalVivid = staticCompositionLocalOf { false }

internal enum class NextAccent(@get:StringRes val label: Int, val ink: Long, val pastel: Long,
                               val companionInk: Long, val companionPastel: Long) {
    PURPLE(R.string.next_accent_purple, 0xFF6148A0, 0xFFCEBDFF, 0xFF8A4866, 0xFFFFB0CF),
    BLUE(R.string.next_accent_blue, 0xFF315BA2, 0xFFA9C7FF, 0xFF00696A, 0xFF80D5D5),
    TEAL(R.string.next_accent_teal, 0xFF006A60, 0xFF76D9C7, 0xFF425D91, 0xFFB1C8FF),
    GREEN(R.string.next_accent_green, 0xFF466525, 0xFFACD68B, 0xFF006875, 0xFF80D4E2),
    ORANGE(R.string.next_accent_orange, 0xFF934916, 0xFFFFB68A, 0xFF6B5F10, 0xFFD9CC78),
    MIKU(R.string.next_accent_miku, 0xFF006F67, 0xFF83DBD0, 0xFF884465, 0xFFFFB8D5),
    RIN(R.string.next_accent_rin, 0xFF8A4D13, 0xFFFFBC80, 0xFF665481, 0xFFD6BFFF),
    LEN(R.string.next_accent_len, 0xFF725B00, 0xFFEFCE64, 0xFF36676C, 0xFF98D4DC),
    LUKA(R.string.next_accent_luka, 0xFF943963, 0xFFFFB4D3, 0xFF60548E, 0xFFD2C1FF),
    KAITO(R.string.next_accent_kaito, 0xFF284FA0, 0xFFB0C7FF, 0xFF006873, 0xFF81D9EA),
    MEIKO(R.string.next_accent_meiko, 0xFFA52C34, 0xFFFFB3B4, 0xFF735537, 0xFFFFD0A4),
    TIANYI(R.string.next_accent_tianyi, 0xFF18628A, 0xFF9CD2FF, 0xFF604F89, 0xFFD6BFFF),
    YANHE(R.string.next_accent_yanhe, 0xFF46636C, 0xFFB2D2DD, 0xFF48634A, 0xFFB4D4B7),
    LING(R.string.next_accent_ling, 0xFF9A304D, 0xFFFFB2C4, 0xFF6A5420, 0xFFFADB8E),
    LONGYA(R.string.next_accent_longya, 0xFF326335, 0xFFA2D79F, 0xFF675828, 0xFFE2CD8B),
    MOKE(R.string.next_accent_moke, 0xFF006386, 0xFF8FDFFF, 0xFF4D5184, 0xFFBEC2FF),
    MOXIAN(R.string.next_accent_moxian, 0xFF714285, 0xFFDDB7F5, 0xFF545B78, 0xFFBDC4EF),
    ROSE(R.string.next_accent_rose, 0xFF934062, 0xFFFFB1CA, 0xFF6D528F, 0xFFD8BBFF);

    fun vivid(dark: Boolean): Color = when (this) {
        PURPLE -> if (dark) Color(0xFFB58AFF) else Color(0xFF7341DD)
        BLUE -> if (dark) Color(0xFF65B6FF) else Color(0xFF005BEA)
        TEAL -> if (dark) Color(0xFF39D9C5) else Color(0xFF007568)
        GREEN -> if (dark) Color(0xFF64DA80) else Color(0xFF147840)
        ORANGE -> if (dark) Color(0xFFFFA24D) else Color(0xFFC24600)
        MIKU -> if (dark) Color(0xFF00E7CA) else Color(0xFF00796F)
        RIN -> if (dark) Color(0xFFFFAB30) else Color(0xFFAE4600)
        LEN -> if (dark) Color(0xFFFFDF2E) else Color(0xFF836300)
        LUKA -> if (dark) Color(0xFFFF89BC) else Color(0xFFC22870)
        KAITO -> if (dark) Color(0xFF609AFF) else Color(0xFF164EE0)
        MEIKO -> if (dark) Color(0xFFFF696F) else Color(0xFFC61024)
        TIANYI -> if (dark) Color(0xFF66CCFF) else Color(0xFF006DB3)
        YANHE -> if (dark) Color(0xFFB9F2EA) else Color(0xFF287279)
        LING -> if (dark) Color(0xFFFF658F) else Color(0xFFC71646)
        LONGYA -> if (dark) Color(0xFF65DF82) else Color(0xFF087738)
        MOKE -> if (dark) Color(0xFF39DCFF) else Color(0xFF007296)
        MOXIAN -> if (dark) Color(0xFFD790FF) else Color(0xFF8738AA)
        ROSE -> if (dark) Color(0xFFFF80BB) else Color(0xFFD20064)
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun nextColors(dark: Boolean, accent: NextAccent, vivid: Boolean = false): ColorScheme {
    val base = if (dark) darkColorScheme() else expressiveLightColorScheme()
    if (vivid) {
        val paper = if (dark) Color.Black else Color.White
        val text = if (dark) Color(0xFFF7F7FA) else Color(0xFF19191C)
        val muted = if (dark) Color(0xFFACACB4) else Color(0xFF65656E)
        val inset = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
        val primary = accent.vivid(dark)
        val onAccent = if (dark) Color.Black else Color.White
        fun gray(amount: Float): Color {
            val level = if (dark) amount else 1f - amount
            return Color(level, level, level)
        }
        val bubble = lerp(paper, primary, if (dark) .40f else .18f)
        return base.copy(
            background = paper, surface = paper, onBackground = text, onSurface = text, surfaceTint = paper,
            surfaceContainerLowest = paper, surfaceContainerLow = if (dark) Color(0xFF101012) else Color(0xFFFAFAFC), surfaceContainer = inset,
            surfaceContainerHigh = if (dark) Color(0xFF242426) else Color(0xFFEFEFF3), surfaceContainerHighest = if (dark) Color(0xFF333336) else Color(0xFFE6E6EB),
            surfaceVariant = inset, onSurfaceVariant = muted,
            surfaceBright = if (dark) gray(.25f) else paper, surfaceDim = if (dark) paper else gray(.21f),
            inverseSurface = text, inverseOnSurface = paper, inversePrimary = accent.vivid(!dark),
            outline = gray(.54f), outlineVariant = if (dark) Color(0xFF39393D) else Color(0xFFDADADF),
            primary = primary, onPrimary = onAccent, primaryContainer = bubble, onPrimaryContainer = text,
            secondary = primary, onSecondary = onAccent, secondaryContainer = if (dark) Color(0xFF303034) else Color(0xFFE9E9EE), onSecondaryContainer = text,
            tertiary = primary, onTertiary = onAccent, tertiaryContainer = gray(.28f), onTertiaryContainer = text,
        )
    }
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
                       dynamic: Boolean = NextAccent.dynamic(LocalContext.current),
                       vivid: Boolean = NextAccent.vividEnabled(LocalContext.current), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = remember(context, accent, dark, dynamic, vivid) {
        if (dynamic && Build.VERSION.SDK_INT >= 31) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else nextColors(dark, accent, vivid)
    }
    CompositionLocalProvider(LocalVivid provides (vivid && !dynamic)) {
        MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(),
            typography = appType, content = content)
    }
}
