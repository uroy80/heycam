@file:OptIn(ExperimentalTextApi::class)

package heycam.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/*
 * One family, Libre Franklin (OFL-1.1; licence in assets/licences, fetched by fetch-fonts.sh): res/font/libre_franklin.ttf,
 * variable (wght). Variable fonts need API 26+; minSdk is 28, so there is no static fallback.
 */

/** Libre Franklin is one variable file (wght 100–900); the roles use these weights. */
private val LibreFranklin = FontFamily(
    listOf(400, 500, 600, 650, 700).map { w ->
        Font(
            resId = R.font.libre_franklin,
            weight = FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(w)),
        )
    },
)

private val Centred = LineHeightStyle(alignment = LineHeightStyle.Alignment.Center, trim = LineHeightStyle.Trim.None)

private fun style(
    family: FontFamily,
    weight: Int,
    size: TextUnit,
    lineHeight: TextUnit,
    tracking: TextUnit = 0.em,
    tabularFigures: Boolean = false,
) = TextStyle(
    fontFamily = family,
    fontWeight = FontWeight(weight),
    fontSize = size,
    lineHeight = lineHeight,
    letterSpacing = tracking,
    fontFeatureSettings = if (tabularFigures) "tnum" else null,
    lineHeightStyle = Centred,
)

/** Type roles by job. Composables apply colours. */
@Immutable
data class HeycamType(
    val nameplate: TextStyle,
    val display: TextStyle,
    val headline: TextStyle,
    val title: TextStyle,
    val rowTitle: TextStyle,
    val tab: TextStyle,
    val tabSelected: TextStyle,
    val lede: TextStyle,
    val reading: TextStyle,
    val caption: TextStyle,
    val body: TextStyle,
    val label: TextStyle,
    val button: TextStyle,
    val hint: TextStyle,
    val kicker: TextStyle,
    val sectionHead: TextStyle,
    val dateline: TextStyle,
    val figure: TextStyle,
    val figureStrong: TextStyle,
    val folio: TextStyle,
    val frameNo: TextStyle,
    val modeLabel: TextStyle,
)

val BroadsheetType = HeycamType(
    nameplate = style(LibreFranklin, 700, 22.sp, 26.sp, (-0.03).em),
    display = style(LibreFranklin, 600, 40.sp, 44.sp, (-0.045).em),
    headline = style(LibreFranklin, 600, 28.sp, 33.sp, (-0.03).em),
    title = style(LibreFranklin, 600, 20.sp, 25.sp, (-0.02).em),
    rowTitle = style(LibreFranklin, 500, 16.sp, 21.sp, (-0.01).em),
    tab = style(LibreFranklin, 500, 16.sp, 22.sp),
    tabSelected = style(LibreFranklin, 700, 16.sp, 22.sp),
    lede = style(LibreFranklin, 400, 16.sp, 23.sp),
    reading = style(LibreFranklin, 400, 16.sp, 25.sp),
    caption = style(LibreFranklin, 400, 14.sp, 19.sp),
    body = style(LibreFranklin, 400, 15.sp, 22.sp),
    label = style(LibreFranklin, 500, 15.sp, 20.sp),
    button = style(LibreFranklin, 600, 15.sp, 20.sp),
    hint = style(LibreFranklin, 400, 13.sp, 18.sp),
    kicker = style(LibreFranklin, 600, 12.sp, 15.sp),
    sectionHead = style(LibreFranklin, 600, 15.sp, 20.sp, (-0.01).em),
    dateline = style(LibreFranklin, 500, 13.sp, 17.sp),
    figure = style(LibreFranklin, 400, 13.sp, 17.sp, tabularFigures = true),
    figureStrong = style(LibreFranklin, 600, 13.sp, 17.sp, tabularFigures = true),
    folio = style(LibreFranklin, 600, 15.sp, 18.sp, tabularFigures = true),
    frameNo = style(LibreFranklin, 500, 12.sp, 14.sp, tabularFigures = true),
    modeLabel = style(LibreFranklin, 600, 12.sp, 15.sp),
)

/** Stock Material 3 components inherit the house style through this mapping (theme.json `materialTypography`). */
val BroadsheetMaterialTypography = Typography(
    displayLarge = BroadsheetType.display,
    displayMedium = BroadsheetType.display.copy(fontSize = 34.sp, lineHeight = 37.sp),
    displaySmall = BroadsheetType.display.copy(fontSize = 30.sp, lineHeight = 33.sp),
    headlineLarge = BroadsheetType.headline,
    headlineMedium = BroadsheetType.headline.copy(fontSize = 24.sp, lineHeight = 28.sp),
    headlineSmall = BroadsheetType.title,
    titleLarge = BroadsheetType.title.copy(fontSize = 20.sp, lineHeight = 24.sp),
    titleMedium = style(LibreFranklin, 600, 16.sp, 22.sp),
    titleSmall = style(LibreFranklin, 600, 14.sp, 20.sp),
    bodyLarge = style(LibreFranklin, 400, 16.sp, 24.sp),
    bodyMedium = BroadsheetType.body,
    bodySmall = BroadsheetType.hint,
    labelLarge = BroadsheetType.button,
    labelMedium = style(LibreFranklin, 600, 12.sp, 16.sp, 0.02.em),
    labelSmall = style(LibreFranklin, 600, 11.sp, 14.sp, 0.04.em),
)
