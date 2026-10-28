// The account and backup screens (account-sync design §4.6, §5.11, §6): sign-in, verification, password reset,
// re-authentication, the backup disclosure, recovery keys, devices, deletion and diagnostics. Its routes and graph
// are fixed here; the screens fill in behind them.
plugins { id("heycam.android.feature") }

android { namespace = "heycam.feature.account" }

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:account"))
    implementation(project(":core:sync"))
    implementation(libs.androidx.core.ktx)
}
