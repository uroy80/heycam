package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** VerifyEmailRoute: "I've verified", "Send again" with its cooldown (design §4.2, §4.6). Until it is built: the title and Back. */
@Composable
internal fun VerifyEmailRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_verify_title), onBack = navigator::back) {}
}
