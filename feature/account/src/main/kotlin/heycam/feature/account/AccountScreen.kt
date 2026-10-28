package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * AccountRoute: signed out, unverified and signed in, with the backup rows and banners (design §4.6). Until the
 * account half is built: the title, Back and the Backup part, which shows itself only when signed in and verified.
 */
@Composable
internal fun AccountRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_title), onBack = navigator::back) {
        BackupSection(navigator)
    }
}
