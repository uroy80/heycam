// Backup encryption (account-sync design §6): Tink keysets, the recovery key, the Keystore wrap and Block Store.
// No network. Tink and Block Store are used only here (checkModuleGraph, checkImports).
plugins { id("heycam.android.library"); id("heycam.hilt"); alias(libs.plugins.kotlin.serialization) }
android { namespace = "heycam.core.crypto" }
dependencies {
    api(project(":core:common"))
    implementation(libs.tink.android)
    implementation(libs.gms.blockstore)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
