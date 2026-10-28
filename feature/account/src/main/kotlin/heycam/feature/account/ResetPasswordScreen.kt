package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** ResetPasswordRoute (design §4.2, §4.6). Until it is built: the title and Back. */
@Composable
internal fun ResetPasswordRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_reset_title), onBack = navigator::back) {}
}
