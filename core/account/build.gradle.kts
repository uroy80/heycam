import heycam.buildlogic.AccountFlags
import heycam.buildlogic.FirebaseEnv

// Sign-in (account-sync design §3.1, §3.4, §4): AccountRepository on Firebase Auth, and the Credential Manager piece
// that gets a Google ID token. Firebase, Credential Manager and googleid are used only here (checkModuleGraph,
// checkImports). There is no google-services plugin: src/firebaseDev and src/firebaseProd hold its values.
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
    // Debug builds use the test project, release builds the real one; -Pheycam.firebaseEnv=dev tries a release build
    // against the test project.
    val releaseEnv = FirebaseEnv.of(providers.gradleProperty(FirebaseEnv.PROPERTY).orNull)
    sourceSets {
        getByName("debug").res.directories.add("$projectDir/src/${FirebaseEnv.DEV.folder}/res")
        getByName("release").res.directories.add("$projectDir/src/${releaseEnv.folder}/res")
    }
}
dependencies {
    api(project(":core:common"))
    api(project(":core:domain"))
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.kotlinx.coroutines.play.services)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
}
