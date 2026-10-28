package heycam.buildlogic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class ModuleGraphRulesTest {
    private fun project(configuration: String, target: String) = DependencyDeclaration(configuration, project = target)
    private fun artifact(configuration: String, coordinates: String) = DependencyDeclaration(configuration, module = coordinates)

    @Test
    fun skeletonDependenciesFollowTheRules() {
        val skeleton = mapOf(
            ":core:model" to listOf(artifact("api", "org.jetbrains.kotlinx:kotlinx-coroutines-core")),
            ":core:common" to listOf(project("api", ":core:model")),
            ":core:data" to listOf(
                project("api", ":core:model"), project("api", ":core:common"),
                artifact("implementation", "androidx.room3:room3-runtime"), artifact("ksp", "androidx.room3:room3-compiler"),
                artifact("implementation", "androidx.sqlite:sqlite-bundled"),
                artifact("androidTestImplementation", "androidx.room3:room3-testing"),
            ),
            ":core:ocr" to listOf(
                project("api", ":core:common"),
                artifact("implementation", "com.google.android.gms:play-services-mlkit-text-recognition"),
            ),
            ":core:scanner" to listOf(artifact("implementation", "com.google.android.gms:play-services-mlkit-document-scanner")),
            ":core:pdf" to listOf(artifact("implementation", "com.tom-roush:pdfbox-android")),
            ":core:security" to listOf(project("api", ":core:common"), project("implementation", ":core:data")),
            ":core:export" to listOf(project("implementation", ":core:data"), project("implementation", ":core:imaging"), project("implementation", ":core:pdf")),
            ":core:domain" to listOf(project("implementation", ":core:ocr"), project("implementation", ":core:scanner")),
            ":core:crypto" to listOf(
                project("api", ":core:common"),
                artifact("implementation", "com.google.crypto.tink:tink-android"),
                artifact("implementation", "com.google.android.gms:play-services-auth-blockstore"),
                artifact("implementation", "org.jetbrains.kotlinx:kotlinx-coroutines-play-services"),
            ),
            ":core:account" to listOf(
                project("api", ":core:domain"),
                artifact("implementation", "androidx.credentials:credentials"),
                artifact("implementation", "androidx.credentials:credentials-play-services-auth"),
                artifact("implementation", "com.google.android.libraries.identity.googleid:googleid"),
                artifact("implementation", "com.google.firebase:firebase-bom"),
                artifact("implementation", "com.google.firebase:firebase-auth"),
            ),
            ":core:sync" to listOf(
                project("api", ":core:account"), project("implementation", ":core:data"), project("implementation", ":core:crypto"),
                artifact("implementation", "androidx.work:work-runtime-ktx"),
                artifact("implementation", "com.google.firebase:firebase-firestore"),
                artifact("implementation", "com.google.firebase:firebase-storage"),
            ),
            ":core:testing" to listOf(
                project("api", ":core:domain"), project("api", ":core:export"), project("api", ":core:crypto"),
                project("api", ":core:account"), project("api", ":core:sync"),
            ),
            ":feature:account" to listOf(project("implementation", ":core:account"), project("implementation", ":core:sync")),
            ":feature:scan" to listOf(project("implementation", ":core:scanner"), project("implementation", ":core:imaging"), project("testImplementation", ":core:testing")),
            ":feature:document" to listOf(project("implementation", ":core:imaging"), project("implementation", ":core:designsystem")),
            ":feature:library" to listOf(project("implementation", ":core:domain"), project("implementation", ":core:data")),
            ":app" to listOf(project("implementation", ":feature:library"), project("implementation", ":core:ocr"), project("testImplementation", ":core:testing")),
        )
        skeleton.forEach { (module, declarations) ->
            assertThat(ModuleGraphRules.violations(module, declarations)).isEmpty()
        }
    }

    @Test
    fun featureToFeatureIsRejected() {
        val problems = ModuleGraphRules.violations(":feature:library", listOf(project("implementation", ":feature:export")))
        assertThat(problems).containsExactly(
            "implementation(project(\":feature:export\")): features must not depend on other features; :app connects them",
        )
    }

    @Test
    fun leafModulesStayLeaves() {
        assertThat(ModuleGraphRules.violations(":core:model", listOf(project("api", ":core:common")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:designsystem", listOf(project("api", ":core:model")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:pdf", listOf(project("implementation", ":core:data")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:library", listOf(project("implementation", ":core:scanner")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:export", listOf(project("implementation", ":core:imaging")))).hasSize(1)
    }

    @Test
    fun testingModuleOnlyInTestConfigurations() {
        assertThat(ModuleGraphRules.violations(":core:data", listOf(project("testImplementation", ":core:testing")))).isEmpty()
        assertThat(ModuleGraphRules.violations(":core:data", listOf(project("androidTestImplementation", ":core:testing")))).isEmpty()
        assertThat(ModuleGraphRules.violations(":app", listOf(project("implementation", ":core:testing"))))
            .containsExactly("implementation(project(\":core:testing\")): :core:testing is only for test configurations")
    }

    @Test
    fun restrictedArtifactsStayInTheirModules() {
        assertThat(ModuleGraphRules.violations(":feature:scan", listOf(artifact("implementation", "com.google.mlkit:text-recognition")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:export", listOf(artifact("testImplementation", "com.tom-roush:pdfbox-android")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:export", listOf(artifact("implementation", "com.tom-roush:pdfbox-android")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":app", listOf(artifact("implementation", "androidx.room:room-runtime")))).hasSize(1)
        // Non-feature test code may use them, e.g. an end-to-end test reading back an exported PDF.
        assertThat(ModuleGraphRules.violations(":app", listOf(artifact("androidTestImplementation", "com.tom-roush:pdfbox-android")))).isEmpty()
    }

    @Test
    fun cryptoIsALeaf() {
        assertThat(ModuleGraphRules.violations(":core:crypto", listOf(project("implementation", ":core:data")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:crypto", listOf(project("implementation", ":core:domain")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:settings", listOf(project("implementation", ":core:crypto")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:domain", listOf(project("implementation", ":core:crypto")))).hasSize(1)
    }

    @Test
    fun tinkAndBlockStoreStayInCrypto() {
        assertThat(ModuleGraphRules.violations(":core:data", listOf(artifact("implementation", "com.google.crypto.tink:tink-android"))))
            .containsExactly("implementation(\"com.google.crypto.tink:tink-android\"): Tink and Block Store belongs only in :core:crypto")
        assertThat(ModuleGraphRules.violations(":app", listOf(artifact("implementation", "com.google.android.gms:play-services-auth-blockstore"))))
            .hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:settings", listOf(artifact("testImplementation", "com.google.crypto.tink:tink-android"))))
            .hasSize(1)
        // Other Play services artifacts are not Block Store.
        assertThat(ModuleGraphRules.violations(":core:ocr", listOf(artifact("implementation", "com.google.android.gms:play-services-base")))).isEmpty()
        assertThat(ModuleGraphRules.violations(":core:crypto", listOf(artifact("implementation", "com.google.crypto.tink:tink-android")))).isEmpty()
    }

    @Test
    fun accountAndSyncSitWhereTheDesignPutsThem() {
        assertThat(ModuleGraphRules.violations(":core:account", listOf(project("implementation", ":core:data")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:account", listOf(project("implementation", ":core:sync")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:account", listOf(project("implementation", ":core:crypto")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:sync", listOf(project("implementation", ":core:export")))).hasSize(1)
        // Settings and Library read the account and the backup status through :core:domain, never directly.
        assertThat(ModuleGraphRules.violations(":feature:settings", listOf(project("implementation", ":core:account")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:library", listOf(project("implementation", ":core:sync")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:account", listOf(project("implementation", ":core:crypto")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:domain", listOf(project("implementation", ":core:account")))).hasSize(1)
    }

    @Test
    fun firebaseOnlyInAccountAndSync() {
        assertThat(ModuleGraphRules.violations(":core:data", listOf(artifact("implementation", "com.google.firebase:firebase-firestore"))))
            .containsExactly(
                "implementation(\"com.google.firebase:firebase-firestore\"): Firebase belongs only in :core:account, :core:sync",
            )
        assertThat(ModuleGraphRules.violations(":app", listOf(artifact("implementation", "com.google.firebase:firebase-auth")))).hasSize(1)
        assertThat(ModuleGraphRules.violations(":feature:account", listOf(artifact("implementation", "com.google.firebase:firebase-auth"))))
            .hasSize(1)
    }

    @Test
    fun analyticsCrashAndMessagingAreBannedEverywhere() {
        listOf(
            "com.google.firebase:firebase-analytics", "com.google.firebase:firebase-crashlytics", "com.google.firebase:firebase-perf",
            "com.google.firebase:firebase-messaging", "com.google.firebase:firebase-installations", "com.google.firebase:firebase-iid",
            "com.google.firebase:firebase-config", "com.google.firebase:firebase-inappmessaging-display",
            "com.google.firebase:firebase-dynamic-links", "com.google.firebase:firebase-functions",
            "com.google.android.gms:play-services-measurement-api", "com.google.android.gms:play-services-ads-lite",
        ).forEach { coordinates ->
            assertWithMessage(coordinates).that(ModuleGraphRules.violations(":core:account", listOf(artifact("implementation", coordinates))))
                .containsExactly("implementation(\"$coordinates\"): Analytics, crash reporting, messaging and ads SDKs (PLAN P2) is not allowed in heycam")
        }
        assertThat(ModuleGraphRules.violations(":core:sync", listOf(artifact("implementation", "com.google.firebase:firebase-appcheck-playintegrity"))))
            .isEmpty()
    }

    @Test
    fun credentialManagerOnlyInAccountAndWorkManagerOnlyInSync() {
        assertThat(ModuleGraphRules.violations(":feature:account", listOf(artifact("implementation", "androidx.credentials:credentials"))))
            .containsExactly("implementation(\"androidx.credentials:credentials\"): Credential Manager belongs only in :core:account")
        assertThat(ModuleGraphRules.violations(":core:sync", listOf(artifact("implementation", "com.google.android.libraries.identity.googleid:googleid"))))
            .hasSize(1)
        assertThat(ModuleGraphRules.violations(":core:account", listOf(artifact("implementation", "androidx.work:work-runtime-ktx"))))
            .containsExactly("implementation(\"androidx.work:work-runtime-ktx\"): WorkManager belongs only in :core:sync")
        assertThat(ModuleGraphRules.violations(":app", listOf(artifact("implementation", "androidx.work:work-runtime")))).hasSize(1)
        // Test code outside the features may drive WorkManager (work-testing in :core:sync's tests).
        assertThat(ModuleGraphRules.violations(":core:testing", listOf(artifact("testImplementation", "androidx.work:work-testing")))).isEmpty()
    }

    @Test
    fun nothingDependsOnTheApp() {
        assertThat(ModuleGraphRules.violations(":feature:tools", listOf(project("implementation", ":app"))))
            .containsExactly("implementation(project(\":app\")): nothing depends on :app")
    }

    @Test
    fun unknownModuleNeedsARule() {
        assertThat(ModuleGraphRules.violations(":core:camera", emptyList()))
            .containsExactly(":core:camera has no dependency rule; add one to ModuleGraphRules (PLAN §3.2)")
    }

    @Test
    fun declarationsSurviveEncoding() {
        val declarations = listOf(project("kspDebug", ":core:data"), artifact("api", "group:name"))
        assertThat(declarations.map { DependencyDeclaration.decode(it.encode()) }).isEqualTo(declarations)
    }
}
