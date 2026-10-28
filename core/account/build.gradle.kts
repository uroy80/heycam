import heycam.buildlogic.AccountFlags

// Sign-in (account-sync design §3.1, §4): AccountRepository, EntitlementRepository and the Credential Manager piece
// that gets a Google ID token. Firebase arrives in wave 3; until then the "unavailable" bindings keep every build
// signed out. Credential Manager and googleid are used only here (checkModuleGraph, checkImports).
plugins { id("heycam.android.library"); id("heycam.hilt") }
android {
    namespace = "heycam.core.account"
    buildFeatures.buildConfig = true
    buildTypes.configureEach {
        val flags = AccountFlags.of(
            providers.gradleProperty(AccountFlags.ACCOUNTS_PROPERTY).orNull,
            providers.gradleProperty(AccountFlags.BACKUP_PROPERTY).orNull,
            name,
        )
        buildConfigField("boolean", "ACCOUNTS_ENABLED", "${flags.accounts}")
    }
}
dependencies {
    api(project(":core:common"))
    api(project(":core:domain"))
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
}
