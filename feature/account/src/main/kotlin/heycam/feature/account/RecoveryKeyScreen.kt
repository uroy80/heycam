package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** RecoveryKeyRoute: BackupController.keyToShow under FLAG_SECURE, then the last group (design §4.6, §6). Until it is built: the title and Back. */
@Composable
internal fun RecoveryKeyRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_recovery_key_title), onBack = navigator::back) {}
}
