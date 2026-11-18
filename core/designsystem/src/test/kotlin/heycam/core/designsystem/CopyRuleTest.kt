package heycam.core.designsystem

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** What [CopyRule] catches, and the plain statements of fact it lets through (the policy needs those). */
class CopyRuleTest {
    @Test
    fun catchesReassuranceFiller() {
        listOf(
            "Your scans stay on your phone.",
            "Recognised on this phone. Check names and numbers.",
            "Everything stays on this device.",
            "Scans are kept on your phone.",
            "Your documents remain on the phone.",
            "Scans live only on your phones.",
            "Your files are only on this device.",
            "Your scans don't leave your phone.",
            "Your data doesn’t leave your phone.",
            "It will not leave the device.",
            "Your scans never leave your phone.",
            "heycam never uploads anything.",
            "Processing is on-device only.",
            "Text recognition works offline only.",
            "Text recognition happens only on device.",
            "We can't read your scans.",
            "We cannot access your files.",
            "We never see your documents.",
            "We don't look at your scans.",
            "Your scans are not sent to us.",
            "Your text isn't uploaded to us.",
            "Nothing is uploaded.",
            "Nothing gets shared.",
            "Your data is safe.",
            "Your scans are secure with heycam.",
            "No tracking, no ads.",
            "100% offline.",
            "A private scanner.",
        ).forEach { copy ->
            assertWithMessage("\"$copy\" passes").that(CopyRule.fillerIn(copy)).isNotEmpty()
        }
    }

    @Test
    fun letsPlainFactsThrough() {
        listOf(
            "When files leave your phone",
            "Your choices, such as theme and export defaults, are stored on the phone.",
            "Google says the document scanner runs on the device.",
            "Uninstalling heycam removes all of its data from the phone.",
            "Your recovery key is shown to you once; we never receive it.",
            "Images and recognised text are not on Google's list.",
            "heycam sends nothing there.",
            "Scans on your phone, until you delete them in heycam or uninstall it.",
            "Sign-in requests travel to Firebase over HTTPS.",
        ).forEach { copy ->
            assertWithMessage("\"$copy\" fails").that(CopyRule.fillerIn(copy)).isEmpty()
        }
    }

    @Test
    fun findsRetentionPeriods() {
        assertWithMessage("trash").that(CopyRule.retentionIn("Deleted scans wait in Trash for 30 days."))
            .isEqualTo("30 days")
        assertWithMessage("a week").that(CopyRule.retentionIn("Deleted within 1 week.")).isEqualTo("1 week")
        assertWithMessage("no period").that(CopyRule.retentionIn("Android 12 and later, 2 GB of RAM")).isNull()
    }
}
