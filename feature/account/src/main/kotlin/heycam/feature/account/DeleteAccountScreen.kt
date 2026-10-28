package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** DeleteAccountRoute: confirm, re-authenticate, then BackupController.deleteAccount (design §8.1). Until it is built: the title and Back. */
@Composable
internal fun DeleteAccountRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_delete_title), onBack = navigator::back) {}
}
