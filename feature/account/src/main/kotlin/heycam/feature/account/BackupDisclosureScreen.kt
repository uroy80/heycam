package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** BackupDisclosureRoute: the prominent disclosure; Back or "Not now" is no consent (design §4.6). Until it is built: the title and Back. */
@Composable
internal fun BackupDisclosureRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_backup_disclosure_title), onBack = navigator::back) {}
}
