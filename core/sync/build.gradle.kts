import heycam.buildlogic.AccountFlags

// Backup and sync (account-sync design §3.1, §5): BackupController, SyncBootstrap and the WorkManager set-up. The
// engine (SyncEngine, Firestore and Storage stores, workers) arrives in wave 3; until then the "unavailable"
// controller keeps backup off and cancels any scheduled work. WorkManager is used only here (checkModuleGraph,
// checkImports), never with expedited or foreground work (PLAN D8).
plugins { id("heycam.android.library"); id("heycam.hilt") }
android {
    namespace = "heycam.core.sync"
    buildFeatures.buildConfig = true
    buildTypes.configureEach {
        val flags = AccountFlags.of(
            providers.gradleProperty(AccountFlags.ACCOUNTS_PROPERTY).orNull,
            providers.gradleProperty(AccountFlags.BACKUP_PROPERTY).orNull,
            name,
        )
        buildConfigField("boolean", "BACKUP_ENABLED", "${flags.backup}")
    }
}
dependencies {
    api(project(":core:common"))
    api(project(":core:domain"))
    api(project(":core:account"))
    implementation(project(":core:data"))
    implementation(project(":core:crypto"))
    implementation(libs.androidx.work.runtime.ktx)
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
}
