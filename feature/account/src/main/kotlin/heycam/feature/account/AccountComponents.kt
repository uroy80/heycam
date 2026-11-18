package heycam.feature.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import heycam.core.common.SiteLinks
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.focusRing

/** The site pages the account screens link to (design §10.3, §10.4); they open in the browser. */
internal const val TERMS_URL = SiteLinks.TERMS
internal const val PRIVACY_URL = SiteLinks.PRIVACY_POLICY

/**
 * "Continue with Google" as Google's branding guidelines draw it: the standard colour G on white with a grey outline
 * by day, on near-black at night, in Roboto Medium (the system font). The only button heycam does not print in ink.
 */
@Composable
internal fun GoogleButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val dark = Heycam.colors.isDark
    val fill = if (dark) Color(0xFF131314) else Color(0xFFFFFFFF)
    val outline = if (dark) Color(0xFF8E918F) else Color(0xFF747775)
    val ink = if (dark) Color(0xFFE3E3E3) else Color(0xFF1F1F1F)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, outline),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = fill,
            contentColor = ink,
            disabledContainerColor = fill.copy(alpha = 0.38f),
            disabledContentColor = ink.copy(alpha = 0.38f),
        ),
        contentPadding = PaddingValues(horizontal = 12.dp),
        modifier = modifier.focusRing().heightIn(min = HeycamSize.button),
    ) {
        Image(painterResource(R.drawable.account_ic_google), contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            stringResource(R.string.account_continue_google),
            style = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/**
 * "By continuing, you agree to the Terms and Privacy policy." under the sign-in buttons, so it is read before an
 * account exists (design §4.6, §10.4). Both words are links that open the site page in the browser.
 */
@Composable
internal fun TermsNote(modifier: Modifier = Modifier) {
    val c = Heycam.colors
    val terms = stringResource(R.string.account_terms)
    val privacy = stringResource(R.string.account_privacy)
    val sentence = stringResource(R.string.account_terms_note, terms, privacy)
    val links = TextLinkStyles(SpanStyle(color = c.ink, textDecoration = TextDecoration.Underline))
    val text = buildAnnotatedString {
        var at = 0
        listOf(terms to TERMS_URL, privacy to PRIVACY_URL)
            .map { (word, url) -> Triple(sentence.indexOf(word), word, url) }
            .filter { it.first >= 0 }
            .sortedBy { it.first }
            .forEach { (start, word, url) ->
                append(sentence.substring(at, start))
                withLink(LinkAnnotation.Url(url, links)) { append(word) }
                at = start + word.length
            }
        append(sentence.substring(at))
    }
    Text(text, style = Heycam.type.caption, color = c.muted, modifier = modifier)
}

/**
 * One error line in accent (what happened, what to do), announced by TalkBack when it appears. The icon stays
 * centred on the first line when the text wraps.
 */
@Composable
internal fun ErrorLine(text: String, modifier: Modifier = Modifier) {
    val c = Heycam.colors
    val style = Heycam.type.label
    val firstLine = with(LocalDensity.current) { style.lineHeight.toDp() }
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.height(firstLine), contentAlignment = Alignment.Center) {
            Icon(HeycamIcons.Error, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            style = style,
            color = c.accent,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Vertical rhythm of the account forms. */
internal val FieldGap = Arrangement.spacedBy(16.dp)
