package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** BackupDiagnosticsRoute: the counts of BackupController.diagnostics and Share (design §4.9). Until it is built: the title and Back. */
@Composable
internal fun BackupDiagnosticsRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_diagnostics_title), onBack = navigator::back) {}
}
