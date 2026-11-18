// The account and backup screens (account-sync design §4.6, §5.11, §6): sign-in, verification, password reset,
// re-authentication, the backup disclosure, recovery keys, devices, deletion and diagnostics. Its routes and graph
// are fixed here; the screens fill in behind them.
plugins {
    id("heycam.android.feature")
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "heycam.feature.account"
    // Screenshot tests run on Robolectric native graphics; "hardware" pixel copy renders layers like a device.
    testOptions.unitTests.all { it.systemProperty("robolectric.pixelCopyRenderMode", "hardware") }
}

roborazzi {
    // Goldens live in the repo; `recordRoborazziDebug` writes them, `verifyRoborazziDebug` (CI) compares.
    outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:account"))
    implementation(project(":core:sync"))
    // FileStore.exportDir and the exports FileProvider: "Backup diagnostics" shares a text file like an export.
    implementation(project(":core:data"))
    implementation(project(":core:export"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)

    // The real graph in tests: hiltViewModel() with the fakes of :core:testing (FakeAccountModule, FakeSyncModule).
    testImplementation(project(":core:testing"))
    kspTest(libs.hilt.compiler)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
}
