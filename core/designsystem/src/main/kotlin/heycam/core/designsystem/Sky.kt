package heycam.core.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp

/** How much of the sky's colour the wash at the top of a screen carries. */
internal const val WASH = 0.42f

private val WashHeight = 260.dp

/** Home's sky, [height] tall, lit from its top right corner. */
fun DrawScope.drawSky(colors: HeycamColors, height: Float) {
    val size = Size(size.width, height)
    drawRect(Brush.linearGradient(colors.sky, Offset(size.width * 0.1f, 0f), Offset(size.width * 0.3f, height)), size = size)
    val light = Color.White.copy(alpha = if (colors.isDark) 0.10f else 0.42f)
    drawRect(Brush.radialGradient(listOf(light, light.copy(alpha = 0f)), Offset(size.width * 0.95f, 0f), size.width * 1.1f), size = size)
}

/** The background of every other screen: paper, with a little of the sky behind the top bar. */
fun Modifier.skyWash(colors: HeycamColors) = drawBehind {
    drawRect(colors.paper)
    val height = WashHeight.toPx().coerceAtMost(size.height)
    val wash = Size(size.width, height)
    drawRect(Brush.horizontalGradient(listOf(colors.sky[0], colors.sky[2], colors.sky[4])), size = wash, alpha = WASH)
    drawRect(Brush.verticalGradient(listOf(colors.paper.copy(alpha = 0f), colors.paper), endY = height), size = wash)
}
