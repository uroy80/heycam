package heycam.core.designsystem

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp

/** Who is signed in, as a circle: their picture, or the first letter of [name]. The name stands beside it, so TalkBack skips it. */
@Composable
fun Avatar(photo: ImageBitmap?, name: String?, size: Dp, modifier: Modifier = Modifier) {
    val c = Heycam.colors
    Box(
        modifier.size(size).clip(CircleShape).background(c.ink).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (photo != null) {
            Image(photo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            // Sized by the circle, not by the font scale.
            val letter = with(LocalDensity.current) { (size * 0.42f).toSp() }
            val initial = name?.trim().orEmpty().let { if (it.isEmpty()) "" else String(Character.toChars(it.codePointAt(0))).uppercase() }
            Text(initial, style = Heycam.type.title.copy(fontSize = letter, lineHeight = letter), color = c.paper)
        }
    }
}
