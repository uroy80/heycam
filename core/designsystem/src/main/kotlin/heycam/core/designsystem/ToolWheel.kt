package heycam.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.launch

/** A card on the [ToolWheel]. */
@Immutable
data class WheelTool(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/** Degrees from one card to the next. */
private const val PITCH = 23.5f

/** The wheel is drawn for this width and grows a little on wider screens. */
private val DESIGN_WIDTH = 390.dp
private const val MAX_SCALE = 1.2f

private val OUTER = 450.dp
private val INNER = 304.dp
private val GAP = 9.dp
private val CORNER = 18.dp
private val WHEEL_HEIGHT = 268.dp
private val CARD_WIDTH = 176.dp

/**
 * Tools as cards on the rim of a big wheel, the first on top. Turning it sideways brings the others round, without
 * an end; a tap on any card runs it. [hub] sits under the top card, where the wheel's axle would show.
 *
 * Only three cards show at a time, so TalkBack also finds every tool in the actions menu of each card, and keyboard
 * focus turns the wheel to the focused card.
 */
@Composable
fun ToolWheel(tools: List<WheelTool>, modifier: Modifier = Modifier, hub: @Composable BoxScope.() -> Unit = {}) {
    require(tools.size >= 5) { "a wheel needs enough cards to fill its rim" }
    val c = Heycam.colors
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var resting by rememberSaveable { mutableFloatStateOf(0f) }
    val reduced = Heycam.reducedMotion
    var arrived by rememberSaveable { mutableStateOf(false) }
    val turn = remember { Animatable(if (arrived || reduced) resting else resting - ARRIVAL) }
    fun settle(target: Float) {
        resting = target
        scope.launch {
            if (reduced) turn.snapTo(target) else turn.animateTo(target, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow))
        }
    }
    // The first time, the wheel rolls into place.
    LaunchedEffect(Unit) {
        if (!arrived) settle(resting)
        arrived = true
    }
    val all = tools.map { tool -> CustomAccessibilityAction(tool.label) { tool.onClick(); true } }

    val window = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        // At the screen's edges the rim runs off; beside something else (landscape) it fades out instead.
        val beside = maxWidth < window - 1.dp
        val scale = (maxWidth / DESIGN_WIDTH).coerceIn(0.8f, MAX_SCALE)
        val outer = OUTER * scale
        val inner = INNER * scale
        // Down to the lower corners, which hang below the middle of the inner edge.
        val cardHeight = outer - inner * cos(PITCH / 2 * PI.toFloat() / 180f)
        // One card's travel along the middle of the rim.
        val step = with(density) { ((outer + inner) / 2).toPx() } * PITCH * PI.toFloat() / 180f
        val shape = remember(scale, density) {
            with(density) { rimCard(outer.toPx(), inner.toPx(), (GAP * scale).toPx(), (CORNER * scale).toPx()) }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(WHEEL_HEIGHT * scale)
                .then(if (beside) Modifier.fadingSides() else Modifier.clipToBounds())
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta -> scope.launch { turn.snapTo(turn.value - delta / step) } },
                    onDragStopped = { velocity -> settle((turn.value - (velocity * FLING_SECONDS / step).coerceIn(-2f, 2f)).roundToInt().toFloat()) },
                ),
            contentAlignment = Alignment.TopCenter,
        ) {
            tools.forEachIndexed { i, tool ->
                key(i) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .graphicsLayer {
                                // The axle is far below the card: turn around it.
                                transformOrigin = TransformOrigin(0.5f, outer / cardHeight)
                                rotationZ = around(i - turn.value, tools.size) * PITCH
                                this.shape = shape
                                clip = true
                            }
                            .size(CARD_WIDTH * scale, cardHeight)
                            .background(Brush.verticalGradient(0f to c.card, 0.45f to c.card, 1f to c.cardFoot))
                            .onFocusChanged { if (it.isFocused) settle(turn.value + around(i - turn.value, tools.size)) }
                            .clickable(role = Role.Button, onClick = tool.onClick)
                            .semantics { customActions = all }
                            .padding(top = 24.dp * scale),
                    ) {
                        Box(
                            Modifier.size(54.dp * scale).clip(CircleShape).background(c.discs[i % c.discs.size]),
                            contentAlignment = Alignment.Center,
                        ) { Icon(tool.icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(26.dp * scale)) }
                        Spacer(Modifier.height(10.dp * scale))
                        // The card cannot grow, so its one or two words stop growing at 1.3x.
                        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
                            Text(
                                tool.label,
                                style = Heycam.type.button,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 24.dp),
                            )
                        }
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp * scale), contentAlignment = Alignment.Center, content = hub)
        }
    }
}

private fun Modifier.fadingSides() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val fade = 64.dp.toPx() / size.width
    drawRect(
        Brush.horizontalGradient(0f to Color.Transparent, fade to Color.Black, 1 - fade to Color.Black, 1f to Color.Transparent),
        blendMode = BlendMode.DstIn,
    )
}

/** How far back the wheel starts when it first appears, in cards. */
private const val ARRIVAL = 0.7f

private const val FLING_SECONDS = 0.18f

/** Where a card [offset] places from the top sits on an endless wheel of [count] cards: in -count/2 until count/2. */
internal fun around(offset: Float, count: Int): Float {
    val turns = floor((offset + count / 2f) / count)
    return offset - turns * count
}

/**
 * A slice of the rim with parallel gaps and rounded corners, in a box whose top centre is the rim's highest point and
 * whose height reaches the lower corners.
 */
private fun rimCard(outer: Float, inner: Float, gap: Float, corner: Float) = GenericShape { size, _ ->
    val cx = size.width / 2
    val cy = outer
    val half = Math.toRadians(PITCH / 2.0)
    // Half the slice's angle at a radius: the gap keeps its width all the way down.
    fun edge(radius: Float) = half - asin(gap / 2.0 / radius)
    fun x(radius: Float, angle: Double) = (cx + radius * sin(angle)).toFloat()
    fun y(radius: Float, angle: Double) = (cy - radius * cos(angle)).toFloat()
    fun degrees(angle: Double) = Math.toDegrees(angle).toFloat()

    val a = edge(outer)
    val b = edge(inner)
    val outerArc = a - corner / outer
    val innerArc = b - corner / inner
    arcTo(Rect(cx - outer, cy - outer, cx + outer, cy + outer), degrees(-outerArc) - 90f, 2 * degrees(outerArc), true)
    quadraticTo(x(outer, a), y(outer, a), x(outer - corner, edge(outer - corner)), y(outer - corner, edge(outer - corner)))
    lineTo(x(inner + corner, edge(inner + corner)), y(inner + corner, edge(inner + corner)))
    quadraticTo(x(inner, b), y(inner, b), x(inner, innerArc), y(inner, innerArc))
    arcTo(Rect(cx - inner, cy - inner, cx + inner, cy + inner), degrees(innerArc) - 90f, -2 * degrees(innerArc), false)
    quadraticTo(x(inner, -b), y(inner, -b), x(inner + corner, -edge(inner + corner)), y(inner + corner, -edge(inner + corner)))
    lineTo(x(outer - corner, -edge(outer - corner)), y(outer - corner, -edge(outer - corner)))
    quadraticTo(x(outer, -a), y(outer, -a), x(outer, -outerArc), y(outer, -outerArc))
    close()
}
