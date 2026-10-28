package heycam.feature.account

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.SheetFrame
import heycam.core.designsystem.TextButton

/**
 * ReauthRoute: "Confirm it's you" for [reason], a sheet at the bottom of the screen that asked (design §4.5, §4.6).
 * Success calls [AccountNavigator.reauthenticated]; Cancel or Back starts nothing. Until it is built: the title and
 * Cancel.
 */
@Composable
internal fun ReauthRouteSheet(@Suppress("UNUSED_PARAMETER") reason: ReauthReason, navigator: AccountNavigator) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        SheetFrame(
            title = stringResource(R.string.account_reauth_title),
            modifier = Modifier.widthIn(max = HeycamSize.maxContentWidth).windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            TextButton(stringResource(R.string.account_cancel), onClick = navigator::back)
        }
    }
}
