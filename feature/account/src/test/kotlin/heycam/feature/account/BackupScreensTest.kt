package heycam.feature.account

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import heycam.core.common.SiteLinks
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.PauseReason
import heycam.core.domain.backup.UnavailableReason
import heycam.core.sync.BackupDevice
import heycam.core.sync.BackupError
import heycam.core.sync.BackupOptions
import heycam.core.sync.BackupQuestion
import heycam.core.sync.TypedRecoveryKey
import heycam.core.testing.sync.FakeBackupController
import java.time.Duration
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** The backup screens' labels, lines, roles and enabled states (design §4.6, §5.11, §11.1 Compose semantics). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class BackupScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.parse("2026-10-29T09:00:00Z")
    private val calls = mutableListOf<String>()
    private val on = BackupUiState(visible = true, backup = BackupState.UpToDate(now.minus(Duration.ofMinutes(5))), now = now)

    private val actions = BackupActions(
        onTurnOn = { calls += "turnOn" },
        onTurnOff = { calls += "turnOff" },
        onEnterKey = { calls += "enterKey" },
        onShowKey = { calls += "showKey" },
        onNewKey = { calls += "newKey" },
        onDevices = { calls += "devices" },
        onCheck = { calls += "check" },
        onDiagnostics = { calls += "diagnostics" },
        onUseMobileData = { calls += "mobileData($it)" },
        onOnlyWhileCharging = { calls += "charging($it)" },
        onDeleteBackup = { calls += "deleteBackup" },
        onAnswer = { question, yes -> calls += "answer($question, $yes)" },
    )

    private fun show(content: @Composable () -> Unit) {
        rule.setContent { HeycamTheme(ThemeMode.DayPaper) { content() } }
    }

    private fun section(state: BackupUiState) = show { AccountPage(title = "Account", onBack = {}) { BackupContent(state, actions) } }

    private val ada = Account("uid-ada", "ada@example.com", emailVerified = true, methods = setOf(SignInMethod.PASSWORD))
    private val signedIn = AccountUiState(account = AccountState.SignedIn(ada), backupAvailable = true)
    private val accountActions = AccountActions(
        onBack = {}, onGoogle = {}, onSignInWithEmail = {}, onCreateAccount = {}, onCheckVerified = {}, onSendAgain = {},
        onSignOut = { calls += "signOut" }, onConfirmSignOut = { _, _ -> }, onDismissSignOut = {},
        onDeleteAccount = { calls += "deleteAccount" },
    )

    /** The whole signed-in Account page, where the account's part and the backup's meet (design §4.6). */
    @Composable
    private fun Page(backup: BackupUiState, account: AccountUiState = signedIn) =
        AccountScreen(account, accountActions, SnackbarHostState(), WindowInsets(0.dp, 0.dp, 0.dp, 0.dp), backup, actions)

    private fun page(backup: BackupUiState) = show { Page(backup) }

    private fun action(label: String) = rule.onNode(hasText(label) and hasClickAction() and !isInDialog())

    private fun top(label: String) = action(label).fetchSemanticsNode().positionInRoot.y

    private fun backupSwitch() = rule.onNode(hasText("Backup") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

    @Test
    fun nothingWithoutBackupOrBeforeVerification() {
        page(on.copy(visible = false))
        rule.onNodeWithText("Backup").assertDoesNotExist()
        rule.onNodeWithText("Delete backup").assertDoesNotExist()
        action("Sign out").assertIsEnabled()
        action("Delete account").performScrollTo().assertIsEnabled()
    }

    @Test
    fun thePageEndsWithSignOutThenBothDeletions() {
        page(on)
        val lastRow = rule.onNode(hasText("Only while charging") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .fetchSemanticsNode().positionInRoot.y
        assertThat(lastRow).isLessThan(top("Sign out"))
        assertThat(top("Sign out")).isLessThan(top("Delete backup"))
        assertThat(top("Delete backup")).isLessThan(top("Delete account"))
    }

    @Test
    fun whileEitherPartIsBusyTheOthersActionsWait() {
        var account by mutableStateOf(signedIn)
        var backup by mutableStateOf(on.copy(busy = true))
        show { Page(backup, account) }
        // A backup action runs (up to 20 s): sign-out and both deletions wait for it.
        listOf("Sign out", "Delete backup", "Delete account").forEach { action(it).performScrollTo().assertIsNotEnabled() }

        // The account's call runs (sign-out counting what is not backed up): the backup's actions wait too.
        backup = on
        account = signedIn.copy(busy = true)
        backupSwitch().performScrollTo().assertIsNotEnabled()
        listOf("Recovery key", "Check backup", "Sign out", "Delete backup", "Delete account").forEach {
            action(it).performScrollTo().assertIsNotEnabled()
        }

        account = signedIn
        backupSwitch().performScrollTo().assertIsEnabled()
        listOf("Recovery key", "Check backup", "Sign out", "Delete backup", "Delete account").forEach {
            action(it).performScrollTo().assertIsEnabled()
        }
    }

    @Test
    fun theSwitchCarriesItsStatusLine() {
        section(on)
        backupSwitch().assertIsOn().assertIsEnabled()
        rule.onNodeWithText("Backed up · 5 min ago").assertIsDisplayed()
        backupSwitch().performClick()
        rule.onNodeWithText("Turn off backup?").assertIsDisplayed()
        rule.onNodeWithText("Your backup stays in your account.").assertDoesNotExist() // the title says enough
        rule.onNodeWithText("Turn off").performClick()
        assertThat(calls).containsExactly("turnOff")
    }

    @Test
    fun anActionUnderWayShowsItsProgress() {
        var state by mutableStateOf(on.copy(busy = true))
        show { AccountPage(title = "Account", onBack = {}) { BackupContent(state, actions) } }
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
        backupSwitch().assertIsNotEnabled()
        state = on
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
    }

    @Test
    fun offTheSwitchOpensTheDisclosureAndTheRowsHide() {
        section(on.copy(backup = BackupState.Off))
        backupSwitch().assertIsOff()
        rule.onNodeWithText("Off").assertIsDisplayed()
        rule.onNodeWithText("Devices").assertDoesNotExist()
        rule.onNodeWithText("Use mobile data").assertDoesNotExist()
        backupSwitch().performClick()
        assertThat(calls).containsExactly("turnOn")
    }

    @Test
    fun whileOnTheRowsAndSwitchesWork() {
        section(on.copy(options = BackupOptions(useMobileData = true)))
        rule.onNodeWithText("Devices").performScrollTo().performClick()
        rule.onNodeWithText("Check backup").performScrollTo().performClick()
        rule.onNodeWithText("Backup diagnostics").performScrollTo().performClick()
        rule.onNode(hasText("Use mobile data") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .performScrollTo().assertIsOn().performClick()
        rule.onNode(hasText("Only while charging") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .performScrollTo().assertIsOff().performClick()
        assertThat(calls).containsExactly("devices", "check", "diagnostics", "mobileData(false)", "charging(true)").inOrder()
    }

    @Test
    fun aNewKeyIsAskedForFirst() {
        section(on)
        rule.onNodeWithText("Recovery key").performScrollTo().performClick()
        rule.onNodeWithText("Make a new key?").assertIsDisplayed()
        rule.onNodeWithText("Your old key will stop working.").assertIsDisplayed()
        rule.onNodeWithText("Make new key").performClick()
        assertThat(calls).containsExactly("newKey")
    }

    @Test
    fun deleteBackupIsAskedForFirst() {
        page(on.copy(backup = BackupState.Off)) // a backup can be deleted while this phone has it off
        action("Delete backup").performScrollTo().performClick()
        rule.onNodeWithText("Delete your backup?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertThat(calls).isEmpty()
        action("Delete backup").performScrollTo().performClick()
        rule.onNode(hasText("Delete backup") and hasClickAction() and isInDialog()).performClick()
        assertThat(calls).containsExactly("deleteBackup")
    }

    @Test
    fun withoutKeysOrWhileFrozenTheKeyAndCheckWait() {
        var state by mutableStateOf(on.copy(backup = BackupState.NeedsKey(changedElsewhere = false)))
        show { AccountPage(title = "Account", onBack = {}) { BackupContent(state, actions) } }
        rule.onNode(hasText("Recovery key") and hasClickAction()).performScrollTo().assertIsNotEnabled()
        rule.onNode(hasText("Check backup") and hasClickAction()).performScrollTo().assertIsNotEnabled()
        state = on.copy(backup = BackupState.Frozen)
        rule.onNode(hasText("Recovery key") and hasClickAction()).performScrollTo().assertIsNotEnabled()
        rule.onNode(hasText("Check backup") and hasClickAction()).performScrollTo().assertIsNotEnabled()
        state = on
        rule.onNode(hasText("Recovery key") and hasClickAction()).performScrollTo().assertIsEnabled()
        rule.onNode(hasText("Check backup") and hasClickAction()).performScrollTo().assertIsEnabled()
    }

    @Test
    fun checkingDisablesCheckBackup() {
        section(on.copy(backup = BackupState.Checking(incomplete = true)))
        rule.onNodeWithText("Incomplete. Checking…").assertIsDisplayed()
        rule.onNode(hasText("Check backup") and hasClickAction()).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun statusLines() {
        var state by mutableStateOf(on)
        show { AccountPage(title = "Account", onBack = {}) { BackupContent(state, actions) } }
        val lines = mapOf(
            BackupState.Working(left = 12) to "Backing up · 12 left",
            BackupState.Restoring(pagesDone = 120, pagesTotal = 318) to "Restoring · 120 of 318 pages",
            BackupState.WaitingForWifi(pagesLeft = 1) to "Waiting for Wi-Fi · 1 page left",
            BackupState.Paused(PauseReason.OFFLINE) to "Waiting for a connection",
            BackupState.Paused(PauseReason.DAILY_LIMIT) to "Paused for today",
            BackupState.Paused(PauseReason.SERVER) to "Paused",
            BackupState.Full(usedBytes = 1L shl 30, quotaBytes = 1L shl 30) to "Full · 1.0 of 1.0 GB",
            BackupState.Checking(incomplete = false) to "Checking backup",
            BackupState.UpdateRequired to "Update heycam to keep backing up",
            BackupState.UpToDate(now.minus(Duration.ofHours(3))) to "Backed up · 3 h ago",
            BackupState.UpToDate(now.minus(Duration.ofSeconds(20))) to "Backed up · just now",
        )
        lines.forEach { (backup, line) ->
            state = on.copy(backup = backup)
            rule.onNodeWithText(line).assertIsDisplayed()
        }
    }

    @Test
    fun bannersSayWhatHappenedAndWhatToDo() {
        var state by mutableStateOf(on.copy(backup = BackupState.Removed))
        show { AccountPage(title = "Account", onBack = {}) { BackupContent(state, actions) } }
        rule.onNodeWithText("This phone was removed.").assertIsDisplayed()
        rule.onNodeWithText("Turn on backup").performClick()
        assertThat(calls).containsExactly("turnOn")

        state = on.copy(backup = BackupState.ResetElsewhere)
        rule.onNodeWithText("Backup was reset on another phone.").assertIsDisplayed()

        state = on.copy(backup = BackupState.NeedsKey(changedElsewhere = true))
        rule.onNodeWithText("Your recovery key changed. Enter the new one.").assertIsDisplayed()
        rule.onNodeWithText("Enter key").performClick()
        assertThat(calls).containsExactly("turnOn", "enterKey").inOrder()

        state = on.copy(backup = BackupState.Unavailable(UnavailableReason.NO_PLAY_SERVICES))
        rule.onNodeWithText("Backup needs Google Play services. Install or update it.").assertIsDisplayed()
        backupSwitch().assertIsNotEnabled()

        state = on.copy(backup = BackupState.Frozen)
        rule.onNodeWithText("Backup paused. Email support@edgr.in.").assertIsDisplayed()

        state = on.copy(keyWaiting = true)
        rule.onNodeWithText("Save your new recovery key.").assertIsDisplayed()
        rule.onNodeWithText("Show key").performClick()
        assertThat(calls.last()).isEqualTo("showKey")
    }

    @Test
    fun deletingWaitsThenAsksForSupport() {
        var state by mutableStateOf(on.copy(backup = BackupState.Deleting(since = now.minus(Duration.ofHours(1)))))
        show { Page(state) }
        rule.onNodeWithText("Deleting backup…").assertIsDisplayed()
        backupSwitch().assertIsNotEnabled()
        rule.onNodeWithText("Delete backup").assertDoesNotExist()
        action("Delete account").performScrollTo().assertIsEnabled()

        state = on.copy(backup = BackupState.Deleting(since = now.minus(Duration.ofHours(25))))
        rule.onNodeWithText("Still deleting. Email support@edgr.in.").assertIsDisplayed()
    }

    @Test
    fun oneBannerAtATimeTheMostPressingFirst() {
        var state by mutableStateOf(on.copy(backup = BackupState.Removed, keyChangedNote = true, error = BackupError.Offline))
        show { AccountPage(title = "Account", onBack = {}) { BackupContent(state, actions) } }
        val offline = "No connection. Try again when you're online."
        val note = "Your recovery key was changed on another phone."
        rule.onNodeWithText(offline).assertIsDisplayed() // the last action's error first
        rule.onNodeWithText("This phone was removed.").assertDoesNotExist()
        rule.onNodeWithText(note).assertDoesNotExist()

        state = state.copy(error = null)
        rule.onNodeWithText("This phone was removed.").assertIsDisplayed()
        rule.onNodeWithText(note).assertDoesNotExist()

        state = state.copy(backup = on.backup, keyWaiting = true)
        rule.onNodeWithText("Save your new recovery key.").assertIsDisplayed()
        rule.onNodeWithText(note).assertDoesNotExist()

        state = state.copy(keyWaiting = false)
        rule.onNodeWithText(note).assertIsDisplayed()
    }

    @Test
    fun theReattachQuestionMustBeAnswered() {
        val question = BackupQuestion.DeleteFromBackup(documents = 3)
        section(on.copy(question = question))
        rule.onNodeWithText("Also delete 3 documents from your backup?").assertIsDisplayed()
        rule.onNodeWithText("Deleted here while backup was off.").assertIsDisplayed()
        rule.onNodeWithText("Keep in backup").performClick()
        rule.onNodeWithText("Delete from backup").performClick()
        assertThat(calls).containsExactly("answer($question, false)", "answer($question, true)").inOrder()
    }

    @Test
    fun anotherAccountAsksBeforeAddingScans() {
        val question = BackupQuestion.AddScans(scans = 1, email = "bob@example.com")
        section(on.copy(backup = BackupState.Off, question = question))
        rule.onNodeWithText("Add this phone's 1 scan?").assertIsDisplayed()
        rule.onNode(hasText("bob@example.com") and isInDialog()).assertIsDisplayed() // read whole, though it wraps after "@" or "."
        rule.onNodeWithText("Not now").performClick()
        assertThat(calls).containsExactly("answer($question, false)")
    }

    @Test
    fun anAnswerUnderWayOrFailedShowsInTheQuestion() {
        val question = BackupQuestion.AddScans(scans = 42, email = "ada@example.com")
        var state by mutableStateOf(on.copy(backup = BackupState.Off, question = question, busy = true))
        show { AccountPage(title = "Account", onBack = {}) { BackupContent(state, actions) } }
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate) and isInDialog())
            .assertExists()
        state = state.copy(busy = false, error = BackupError.Offline)
        // In the question, which stays open, and only there: not in a banner behind it.
        rule.onNode(hasText("No connection. Try again when you're online.") and isInDialog()).assertIsDisplayed()
        rule.onAllNodesWithText("No connection. Try again when you're online.").assertCountEquals(1)
        rule.onNodeWithText("Add scans").performClick()
        assertThat(calls).containsExactly("answer($question, true)")
    }

    @Test
    fun addressesBreakOnlyAfterTheAtSignOrADot() {
        assertThat(breakableAddress("ada.lovelace@example.com")).isEqualTo("ada.\u200Blovelace@\u200Bexample.\u200Bcom")
    }

    @Test
    fun theDisclosureIsConsentOnlyByItsButton() {
        var state by mutableStateOf(DisclosureUiState())
        show { BackupDisclosureScreen(state, { calls += "turnOn" }, { calls += "notNow" }, { calls += "devices" }, { calls += "policy" }) }
        rule.onNodeWithText("Turn on backup?").assertIsDisplayed()
        rule.onNodeWithText("Uploads scans and text, end-to-end encrypted, for backup and sync.").assertIsDisplayed()
        rule.onNodeWithText("Privacy policy").performClick()
        rule.onNodeWithText("Not now").performClick()
        rule.onNodeWithText("Turn on backup").performClick()
        assertThat(calls).containsExactly("policy", "notNow", "turnOn").inOrder()

        state = DisclosureUiState(busy = true)
        rule.onNode(hasText("Turn on backup") and hasClickAction()).assertIsNotEnabled()

        state = DisclosureUiState(error = BackupError.TooManyPhones(10))
        rule.onNodeWithText("10 phones are backing up. Remove one to add this phone.").assertIsDisplayed()
        rule.onNodeWithText("Devices").performClick()
        assertThat(calls.last()).isEqualTo("devices")
    }

    @Test
    fun thePrivacyPolicyOpensTheSite() {
        show {
            val context = LocalContext.current
            BackupDisclosureScreen(DisclosureUiState(), {}, {}, {}, onPrivacyPolicy = { openWebPage(context, SiteLinks.PRIVACY_POLICY) })
        }
        rule.onNodeWithText("Privacy policy").performClick()
        val intent = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.data).isEqualTo(Uri.parse("https://heycam.edgr.in/privacy/"))
    }

    @Test
    fun aPhoneWithoutABrowserSaysSo() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true) // no app opens the page
        openWebPage(rule.activity, SiteLinks.PRIVACY_POLICY)
        assertThat(ShadowToast.getTextOfLatestToast()).isEqualTo("No browser found. Install one to open the page.")
    }

    @Test
    fun theRecoveryKeyIsReadGroupByGroupAndConfirmedByItsLastGroup() {
        var state by mutableStateOf(RecoveryKeyUiState(groups = FakeBackupController.KEY.groups))
        show {
            RecoveryKeyScreen(
                state,
                onBack = {},
                onCopy = { calls += "copy" },
                onSave = { calls += "save" },
                onPrint = { calls += "print" },
                onLastGroup = { state = state.copy(lastGroup = it) },
                onDone = { calls += "done" },
            )
        }
        rule.onNodeWithText("Without this key, a new phone can't open your backup.").assertIsDisplayed()
        rule.onNodeWithContentDescription("Group 1 of 8, 0 W 4 F").assertIsDisplayed()
        rule.onNodeWithContentDescription("Group 8 of 8, 9 D K F").assertIsDisplayed()
        rule.onNodeWithText("Copy").performClick()
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Print").performClick()
        rule.onNode(hasText("Done") and hasClickAction()).performScrollTo().assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("9DKF")
        rule.onNode(hasText("Done") and hasClickAction()).assertIsEnabled().performClick()
        assertThat(calls).containsExactly("copy", "save", "print", "done").inOrder()

        state = state.copy(problem = KeyProblem.Mismatch)
        rule.onNodeWithText("That doesn't match the last group.").assertIsDisplayed()
        state = state.copy(problem = KeyProblem.NotSaved)
        rule.onNodeWithText("Couldn't save the file. Try again.").assertIsDisplayed()
    }

    @Test
    fun theRecoveryKeyScreenIsSecure() {
        var shown by mutableStateOf(true)
        show { if (shown) SecureWindow() }
        assertThat(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE).isNotEqualTo(0)
        shown = false
        rule.waitForIdle()
        assertThat(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE).isEqualTo(0)
    }

    @Test
    fun enteringAKeyCountsThenUnlocks() {
        var state by mutableStateOf(EnterKeyUiState(typed = "0W4F BAV7 8", read = TypedRecoveryKey.Partial(9)))
        show { EnterRecoveryKeyScreen(state, onBack = {}, onType = {}, onUnlock = { calls += "unlock" }, onStartOver = { calls += "startOver" }) }
        rule.onNodeWithText("9/32").assertIsDisplayed()
        rule.onNode(hasText("Unlock") and hasClickAction()).assertIsNotEnabled()

        state = EnterKeyUiState(typed = "0W4F BAV7 8U", read = TypedRecoveryKey.Typo, problem = EnterKeyProblem.Typo)
        rule.onNodeWithText("That key has a typo. Check each group.").assertIsDisplayed()

        state = EnterKeyUiState(
            typed = FakeBackupController.OTHER_KEY,
            read = TypedRecoveryKey.Complete(FakeBackupController.OTHER_KEY.split(" ")),
            problem = EnterKeyProblem.WrongKey,
        )
        rule.onNodeWithText("That key doesn't open this backup. Try your newest key.").assertIsDisplayed()
        rule.onNode(hasText("Unlock") and hasClickAction()).assertIsEnabled().performClick()

        rule.onNodeWithText("Lost it? Start over").performClick()
        rule.onNodeWithText("Start over?").assertIsDisplayed()
        rule.onNodeWithText("Deletes your backup and makes a new key.").assertIsDisplayed()
        rule.onNode(hasText("Start over") and hasClickAction() and isInDialog()).performClick()
        assertThat(calls).containsExactly("unlock", "startOver").inOrder()

        // Start over went through: the old backup is being deleted, and the screen waits for the new key.
        state = state.copy(problem = null, startingOver = true)
        rule.onNodeWithText("Deleting backup…").assertIsDisplayed()
        rule.onNode(hasText("Unlock") and hasClickAction()).assertIsNotEnabled()
        rule.onNode(hasText("Lost it? Start over") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun devicesListThePhonesAndRemoveOthers() {
        val pixel8 = BackupDevice("a".repeat(32), "Pixel 8", isThisPhone = true, lastSeen = now)
        val pixel7 = BackupDevice("b".repeat(32), "Pixel 7a", isThisPhone = false, lastSeen = now.minus(Duration.ofDays(3)))
        var removed: BackupDevice? = null
        show {
            val state = DevicesUiState(devices = listOf(pixel8, pixel7), max = 10, busy = false, now = now)
            DevicesScreen(state, onBack = {}, onRemove = { removed = it }, onRetry = {})
        }
        rule.onNode(hasText("Pixel 8") and hasContentDescription("This phone") and hasText("Today")).assertIsDisplayed()
        rule.onNode(hasText("Pixel 7a") and hasText("3 days ago")).assertIsDisplayed()
        rule.onNodeWithContentDescription("Remove Pixel 8").assertDoesNotExist() // this phone turns backup off instead
        rule.onNodeWithContentDescription("Remove Pixel 7a").performClick()
        rule.onNodeWithText("Remove Pixel 7a?").assertIsDisplayed()
        rule.onNode(hasText("Remove") and isInDialog() and hasClickAction()).performClick()
        assertThat(removed).isEqualTo(pixel7)
    }

    @Test
    fun devicesAtTheCapAndOffline() {
        val ten = (1..10).map { BackupDevice("$it".padStart(32, '0'), "Phone $it", isThisPhone = false, lastSeen = now) }
        var state by mutableStateOf(DevicesUiState(devices = ten, max = 10, busy = false, now = now))
        show { DevicesScreen(state, onBack = {}, onRemove = {}, onRetry = { calls += "retry" }) }
        rule.onNodeWithText("10 phones are backing up. Remove one to add this phone.").assertIsDisplayed()
        state = DevicesUiState(busy = false, error = BackupError.Offline)
        rule.onNodeWithText("No connection. Try again when you're online.").assertIsDisplayed()
        rule.onNodeWithText("Try again").performClick()
        assertThat(calls).containsExactly("retry")
    }

    @Test
    fun diagnosticsShowTheTextAndShare() {
        var state by mutableStateOf(DiagnosticsUiState(busy = true))
        show { BackupDiagnosticsScreen(state, onBack = {}, onShare = { calls += "share" }) }
        rule.onNodeWithText("Share").assertDoesNotExist()
        state = DiagnosticsUiState(text = "heycam backup diagnostics\nrows dirty 3\n", busy = false)
        rule.onNodeWithText("heycam backup diagnostics\nrows dirty 3").assertIsDisplayed()
        rule.onNodeWithText("Share").performClick()
        state = state.copy(shareFailed = true)
        rule.onNodeWithText("Couldn't share. Try again.").assertIsDisplayed()
        assertThat(calls).containsExactly("share")
    }

    private fun isInDialog() = hasAnyAncestor(isDialog())
}
