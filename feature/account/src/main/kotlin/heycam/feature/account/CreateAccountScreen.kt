package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** CreateAccountRoute (design §4.2, §4.6). Until it is built: the title and Back. */
@Composable
internal fun CreateAccountRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_create_title), onBack = navigator::back) {}
}
