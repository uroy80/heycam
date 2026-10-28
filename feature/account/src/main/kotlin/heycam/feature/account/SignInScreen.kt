package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** SignInRoute: email and password (design §4.2, §4.6). Until it is built: the title and Back. */
@Composable
internal fun SignInRouteScreen(navigator: AccountNavigator) {
    AccountPage(title = stringResource(R.string.account_sign_in_title), onBack = navigator::back) {}
}
