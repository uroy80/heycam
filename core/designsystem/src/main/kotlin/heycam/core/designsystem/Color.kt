package heycam.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** The palette: soft neutrals, black ink, a deep teal for links, and the pastel sky behind Home. */
@Immutable
data class HeycamColors(
    /** Screen background, app bars, sheets. */
    val paper: Color,
    /** Inputs, segmented options, page cards. */
    val sheet: Color,
    /** The photo well behind a page. */
    val canvas: Color,
    /** Skeletons and transparency. */
    val checker: Color,
    /** Text, thick rules, primary buttons, selected choices. */
    val ink: Color,
    /** Ledes and secondary copy. */
    val ink2: Color,
    /** Labels, captions, hints (at least 4.5:1 on paper, sheet and canvas). */
    val muted: Color,
    /** Decorative hairline; never a control boundary. */
    val rule: Color,
    /** Control boundary (at least 3:1 on paper and sheet; on canvas use [ink]). */
    val line: Color,
    /** Deep teal: links, the current item, focus, progress. Always paired with text or an icon. */
    val accent: Color,
    /** Errors and actions that destroy something. Always paired with text or an icon. */
    val danger: Color,
    /** Type on [ink] or [accent] fills. */
    val onInk: Color,
    val warn: Color,
    val success: Color,
    val accentWash: Color,
    val dangerWash: Color,
    val warnWash: Color,
    val hover: Color,
    val press: Color,
    val selection: Color,
    val scrim: Color,
    /** The sky behind Home, top to bottom. [ink] reads on all of it. */
    val sky: List<Color>,
    /** A tool card on the sky, at its top and at its foot. */
    val card: Color,
    val cardFoot: Color,
    /** The round buttons on the sky. */
    val glass: Color,
    /** The discs behind tool icons. */
    val discs: List<Color>,
    val isDark: Boolean,
)

/** The light theme. */
val DayPaperColors = HeycamColors(
    paper = Color(0xFFF8F7F4), sheet = Color(0xFFFFFFFF), canvas = Color(0xFFEFEDE8), checker = Color(0xFFE8E5DF),
    ink = Color(0xFF0E0F11), ink2 = Color(0xFF34363A), muted = Color(0xFF5E5F63),
    rule = Color(0xFFE4E1DA), line = Color(0xFF87868A),
    accent = Color(0xFF0B666E), danger = Color(0xFFB3261E), onInk = Color(0xFFFFFFFF),
    warn = Color(0xFF8A5200), success = Color(0xFF2D6A3A),
    accentWash = Color(0xFFDDEFEF), dangerWash = Color(0xFFFBE7E4), warnWash = Color(0xFFF8EBD3),
    hover = Color(0xFF0E0F11).copy(alpha = 0.06f), press = Color(0xFF0E0F11).copy(alpha = 0.11f),
    selection = Color(0xFF0B666E).copy(alpha = 0.22f), scrim = Color(0xFF0E0F11).copy(alpha = 0.42f),
    sky = listOf(Color(0xFFA5D7DB), Color(0xFFCBD3B2), Color(0xFFF4CB8C), Color(0xFFDDB7A0), Color(0xFFCBABB6)),
    card = Color(0xFFFFFFFF), cardFoot = Color(0xFFFFF6EE).copy(alpha = 0.62f), glass = Color(0xFFFFFFFF).copy(alpha = 0.55f),
    discs = listOf(Color(0xFFAEDCE0), Color(0xFFF4D7A1), Color(0xFFD5BECB), Color(0xFFC6DDB5), Color(0xFFF1C1AE), Color(0xFFC2CDEB), Color(0xFFDFDFAC)),
    isDark = false,
)

/** The dark theme. */
val NightInkColors = HeycamColors(
    paper = Color(0xFF121316), sheet = Color(0xFF1D1F23), canvas = Color(0xFF0B0C0E), checker = Color(0xFF292B30),
    ink = Color(0xFFF3F2EF), ink2 = Color(0xFFD2D2D4), muted = Color(0xFFA5A6AB),
    rule = Color(0xFF303238), line = Color(0xFF777980),
    accent = Color(0xFF86D3DA), danger = Color(0xFFFF8A7E), onInk = Color(0xFF121316),
    warn = Color(0xFFE7A94A), success = Color(0xFF7FC48B),
    accentWash = Color(0xFF17323A), dangerWash = Color(0xFF3A1D1B), warnWash = Color(0xFF322814),
    hover = Color(0xFFF3F2EF).copy(alpha = 0.06f), press = Color(0xFFF3F2EF).copy(alpha = 0.11f),
    selection = Color(0xFF86D3DA).copy(alpha = 0.30f), scrim = Color(0xFF000000).copy(alpha = 0.60f),
    sky = listOf(Color(0xFF17434B), Color(0xFF28454F), Color(0xFF4A4250), Color(0xFF56394A), Color(0xFF32243A)),
    card = Color(0xFF2B2D32), cardFoot = Color(0xFF24252A).copy(alpha = 0.72f), glass = Color(0xFFFFFFFF).copy(alpha = 0.14f),
    discs = listOf(Color(0xFF2F6E75), Color(0xFF7A5B22), Color(0xFF6A4B5E), Color(0xFF47663A), Color(0xFF80493A), Color(0xFF44527F), Color(0xFF5F6135)),
    isDark = true,
)

/** Anything drawn over a camera preview is the night edition in both themes, so the picture stays the brightest thing. */
object CameraColors {
    val surround = Color(0xFF0D0C0B)
    /** Only for things over the live preview. */
    val chrome = Color(0xFF0D0C0B).copy(alpha = 0.86f)
    val ink = Color(0xFFEFE9DC)
    val muted = Color(0xFFA49D8F)
    /** Marks only (edges, badges, countdown); never text. */
    val accent = Color(0xFFFF5E52)
    /** Crop-mark corners on a detected page. */
    val marks = Color(0xFFF4EFE4)
    val shutterRing = Color(0xFFEFE9DC)
    val shutterDisc = Color(0xFFF4EFE4)
}

/** Feeds stock Material 3 components. Dynamic colour is deliberately off: the palette is the brand. */
fun HeycamColors.toColorScheme(): ColorScheme {
    val other = if (isDark) DayPaperColors else NightInkColors
    return if (isDark) {
        darkColorScheme(
            primary = ink, onPrimary = onInk, primaryContainer = ink, onPrimaryContainer = onInk,
            inversePrimary = other.accent,
            secondary = accent, onSecondary = onInk, secondaryContainer = accentWash, onSecondaryContainer = ink,
            tertiary = warn, onTertiary = onInk, tertiaryContainer = warnWash, onTertiaryContainer = ink,
            background = paper, onBackground = ink,
            surface = paper, onSurface = ink, surfaceVariant = sheet, onSurfaceVariant = muted,
            surfaceTint = paper, inverseSurface = ink, inverseOnSurface = paper,
            error = danger, onError = onInk, errorContainer = dangerWash, onErrorContainer = ink,
            outline = line, outlineVariant = rule, scrim = Color.Black,
            surfaceBright = checker, surfaceDim = canvas,
            surfaceContainerLowest = canvas, surfaceContainerLow = paper, surfaceContainer = paper,
            surfaceContainerHigh = sheet, surfaceContainerHighest = checker,
        )
    } else {
        lightColorScheme(
            primary = ink, onPrimary = onInk, primaryContainer = ink, onPrimaryContainer = onInk,
            inversePrimary = other.accent,
            secondary = accent, onSecondary = onInk, secondaryContainer = accentWash, onSecondaryContainer = ink,
            tertiary = warn, onTertiary = onInk, tertiaryContainer = warnWash, onTertiaryContainer = ink,
            background = paper, onBackground = ink,
            surface = paper, onSurface = ink, surfaceVariant = canvas, onSurfaceVariant = muted,
            surfaceTint = paper, inverseSurface = ink, inverseOnSurface = paper,
            error = danger, onError = onInk, errorContainer = dangerWash, onErrorContainer = ink,
            outline = line, outlineVariant = rule, scrim = Color(0xFF141210),
            surfaceBright = sheet, surfaceDim = canvas,
            surfaceContainerLowest = sheet, surfaceContainerLow = paper, surfaceContainer = paper,
            surfaceContainerHigh = canvas, surfaceContainerHighest = checker,
        )
    }
}
