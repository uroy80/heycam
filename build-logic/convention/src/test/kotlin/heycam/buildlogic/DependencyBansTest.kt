package heycam.buildlogic

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DependencyBansTest {
    @Test
    fun theDesignsFirebaseSetPasses() {
        val allowed = listOf(
            "com.google.firebase:firebase-auth:25.0.0", "com.google.firebase:firebase-firestore:27.0.1",
            "com.google.firebase:firebase-storage:23.0.0", "com.google.firebase:firebase-appcheck-playintegrity:20.0.0",
            "com.google.firebase:firebase-common:23.0.0", "com.google.firebase:firebase-components:20.0.0",
            "com.google.firebase:firebase-encoders-json:18.0.1", "com.google.android.gms:play-services-auth:21.1.1",
            "com.google.android.gms:play-services-mlkit-text-recognition:19.0.1", "androidx.work:work-runtime:2.12.0",
        )
        assertThat(DependencyBans.violations(allowed)).isEmpty()
    }

    @Test
    fun transitiveTrackingSdksAreFound() {
        val resolved = listOf(
            "com.google.firebase:firebase-installations:18.0.0", "com.google.firebase:firebase-installations-interop:17.2.0",
            "com.google.firebase:firebase-analytics:23.0.0", "com.google.android.gms:play-services-measurement-sdk-api:23.0.0",
            "com.google.android.gms:play-services-ads-identifier:18.2.0", "com.google.firebase:firebase-iid:21.1.0",
            "com.google.firebase:firebase-auth:25.0.0",
        )
        assertThat(DependencyBans.violations(resolved)).containsExactly(
            "com.google.android.gms:play-services-ads-identifier",
            "com.google.android.gms:play-services-measurement-sdk-api",
            "com.google.firebase:firebase-analytics",
            "com.google.firebase:firebase-iid",
            "com.google.firebase:firebase-installations",
            "com.google.firebase:firebase-installations-interop",
        ).inOrder()
    }

    @Test
    fun versionsAndDuplicatesCollapse() {
        assertThat(DependencyBans.violations(listOf("com.google.firebase:firebase-functions:23.0.0", "com.google.firebase:firebase-functions")))
            .containsExactly("com.google.firebase:firebase-functions")
    }

    @Test
    fun onlyTheGroupsInQuestionCount() {
        assertThat(DependencyBans.isBanned("com.example", "firebase-analytics")).isFalse()
        assertThat(DependencyBans.isBanned("com.google.android.gms", "play-services-base")).isFalse()
        assertThat(DependencyBans.isBanned("com.google.firebase", "firebase-config-interop")).isTrue()
    }
}
