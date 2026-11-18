// Broadsheet design system: theme, fonts, icons, components (PLAN 4.11). Compose only; no model, no DI.
plugins {
    id("heycam.android.library")
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "heycam.core.designsystem"
    buildFeatures.compose = true
    // Screenshot tests run on Robolectric native graphics; "hardware" pixel copy renders layers like a device.
    testOptions.unitTests.all { it.systemProperty("robolectric.pixelCopyRenderMode", "hardware") }
}

roborazzi {
    // Goldens live in the repo; `recordRoborazziDebug` writes them, `verifyRoborazziDebug` (CI) compares.
    outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
}

/** Hands the Play listing folder (store/, owned with this module) to StoreListingTest as a tracked input. */
class StoreListingDir(
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) val dir: File,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dheycam.storeDir=${dir.absolutePath}")
}

/** Hands the web pages and their stylesheet (docs/, styled by this module) to SitePagesTest as tracked inputs. */
class SitePages(
    @get:Internal val dir: File,
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) val files: FileTree,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dheycam.docsDir=${dir.absolutePath}")
}

/** Hands the string resources of app and every core and feature module to AppCopyTest as tracked inputs. */
class AppStrings(
    @get:Internal val dir: File,
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) val files: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dheycam.rootDir=${dir.absolutePath}")
}

val moduleDirs: List<File> = listOf("core", "feature")
    .flatMap { group -> rootDir.resolve(group).listFiles().orEmpty().filter { it.isDirectory } }
    .plus(rootDir.resolve("app"))
val stringResources: FileCollection = files(
    moduleDirs.map { it.resolve("src/main/res") }
        .filter { it.isDirectory }
        .map { res -> fileTree(res) { include("values*/*.xml") } },
)

tasks.withType<Test>().configureEach {
    jvmArgumentProviders.add(StoreListingDir(rootDir.resolve("store")))
    val docs = rootDir.resolve("docs")
    jvmArgumentProviders.add(SitePages(docs, fileTree(docs) { include("**/*.html", "assets/*.css") }))
    jvmArgumentProviders.add(AppStrings(rootDir, stringResources))
}

dependencies {
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.material3)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    debugImplementation(libs.compose.ui.test.manifest)
}
