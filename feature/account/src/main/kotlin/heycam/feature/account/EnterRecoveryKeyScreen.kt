package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** EnterRecoveryKeyRoute (design §4.6, §6.2). Until it is built: the title and Back. */
@Composable
internal fun EnterRecoveryKeyRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_enter_key_title), onBack = navigator::back) {}
}
