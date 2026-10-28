package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** DevicesRoute: the account's phones and "Remove" (design §4.6, §5.10). Until it is built: the title and Back. */
@Composable
internal fun DevicesRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_devices_title), onBack = navigator::back) {}
}
