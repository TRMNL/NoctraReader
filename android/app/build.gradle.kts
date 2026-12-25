import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// ---- Configuration -------------------------------------------------------------

fun config(name: String, env: String? = null): String =
    env?.let { System.getenv(it) }?.takeIf { it.isNotBlank() }
        ?: (findProperty(name) as String?).orEmpty()

val appVersion = config("noctra.version")
val abis = config("noctra.abis").split(',').map { it.trim() }.filter { it.isNotEmpty() }

/** 1.2.3 -> 10203. Monotonic as long as minor and patch stay below 100. */
fun versionCodeOf(version: String): Int {
    val (major, minor, patch) = (version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0))
    return major * 10_000 + minor * 100 + patch
}

fun String.quoted() = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// ---- Rust core -------------------------------------------------------------------
// The Rust workspace is the repository root (one level above android/).

val rustRoot: File = rootDir.parentFile
val rustJniLibs = layout.buildDirectory.dir("rust/jniLibs")
val uniffiKotlin = layout.buildDirectory.dir("generated/uniffi/kotlin")

/** The SDK from ANDROID_HOME, or from local.properties (which Android Studio writes). */
val androidSdkDir: File? =
    System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
        ?: rootDir.resolve("local.properties").takeIf { it.isFile }?.let { file ->
            Properties().apply { file.inputStream().use { load(it) } }.getProperty("sdk.dir")?.let(::File)
        }

/** ANDROID_NDK_HOME if set, else the newest NDK installed in the SDK (SDK Manager → SDK Tools → NDK). */
val ndkDir: File? =
    System.getenv("ANDROID_NDK_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
        ?: androidSdkDir?.resolve("ndk")?.listFiles()?.filter { it.isDirectory }
            ?.maxByOrNull { dir -> dir.name.split('.').map { it.toIntOrNull() ?: 0 }.fold(0L) { acc, n -> acc * 100_000 + n } }

/**
 * cargo from CARGO_HOME (default ~/.cargo), so the build works even when the IDE
 * was started without rustup's bin folder on its PATH. Falls back to PATH.
 */
val cargo: String = run {
    val home = System.getenv("CARGO_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
        ?: File(System.getProperty("user.home"), ".cargo")
    val exe = if (System.getProperty("os.name").startsWith("Windows")) "cargo.exe" else "cargo"
    home.resolve("bin/$exe").takeIf { it.isFile }?.absolutePath ?: "cargo"
}

val cargoNdkBuild by tasks.registering(Exec::class) {
    group = "rust"
    description = "Cross-compiles noctra-core for every configured ABI with cargo-ndk."
    workingDir = rustRoot
    ndkDir?.let { environment("ANDROID_NDK_HOME", it.absolutePath) }
    val out = rustJniLibs.get().asFile
    commandLine(
        buildList {
            addAll(listOf(cargo, "ndk", "--platform", "26", "-o", out.absolutePath))
            abis.forEach { addAll(listOf("-t", it)) }
            addAll(listOf("build", "--release", "-p", "noctra-core"))
        },
    )
    inputs.dir(rustRoot.resolve("crates"))
    inputs.file(rustRoot.resolve("Cargo.toml"))
    inputs.files(rustRoot.resolve("Cargo.lock")).optional()
    outputs.dir(out)
    doFirst {
        if (ndkDir == null) {
            throw GradleException(
                "Android NDK not found. Install it in Android Studio (SDK Manager → SDK Tools → " +
                    "NDK (Side by side)) or set ANDROID_NDK_HOME.",
            )
        }
    }
}

val generateUniffiBindings by tasks.registering(Exec::class) {
    group = "rust"
    description = "Generates the Kotlin bindings for noctra-core with UniFFI."
    dependsOn(cargoNdkBuild)
    workingDir = rustRoot
    val out = uniffiKotlin.get().asFile
    val library = rustJniLibs.get().asFile.resolve("${abis.first()}/libnoctra_core.so")
    commandLine(
        cargo, "run", "--quiet", "-p", "uniffi-bindgen", "--",
        "generate", "--no-format", "--library", library.absolutePath,
        "--language", "kotlin", "--out-dir", out.absolutePath,
    )
    inputs.file(library)
    outputs.dir(out)
}

// ---- Update log ------------------------------------------------------------------
// CHANGELOG.md at the repository root is bundled as an asset, so "What's new" and the
// update log work offline and always match the installed version.

val changelogAssets = layout.buildDirectory.dir("generated/changelog/assets")

val copyChangelog by tasks.registering(Copy::class) {
    group = "build"
    description = "Bundles CHANGELOG.md as the app's update log."
    from(rustRoot.resolve("CHANGELOG.md"))
    rename { "changelog.md" }
    into(changelogAssets)
}

tasks.named("preBuild") { dependsOn(generateUniffiBindings, copyChangelog) }

// ---- Android ---------------------------------------------------------------------

android {
    namespace = "app.noctra"
    compileSdk = 36
    // Same NDK as cargo-ndk, so AGP can strip the Rust libraries it packages.
    ndkDir?.let { ndkPath = it.absolutePath }

    defaultConfig {
        applicationId = "app.noctra"
        minSdk = 26
        targetSdk = 36
        versionName = appVersion
        versionCode = versionCodeOf(appVersion)

        buildConfigField("String", "GITHUB_REPO", config("noctra.githubRepo").quoted())
        buildConfigField("String", "PLUGIN_REPO", config("noctra.pluginRepo").quoted())
        buildConfigField("String", "THEME_REPO", config("noctra.themeRepo").quoted())
        buildConfigField("String", "MAL_CLIENT_ID", config("noctra.malClientId", env = "MAL_CLIENT_ID").quoted())
        buildConfigField("String", "MAL_REDIRECT_URI", "noctra://mal-auth".quoted())
        // Crash relay (tools/crash-relay) that files crash logs as GitHub issues; empty = offer a
        // filled-in GitHub issue instead.
        buildConfigField("String", "CRASH_REPORT_URL", config("noctra.crashReportUrl", env = "CRASH_REPORT_URL").quoted())
        buildConfigField("String", "ANILIST_CLIENT_ID", config("noctra.anilistClientId", env = "ANILIST_CLIENT_ID").quoted())

        ndk { abiFilters += abis }
    }

    signingConfigs {
        // Release signing comes from the environment (CI secrets). Every
        // release must use the same key or updates will fail to install.
        val keystore = System.getenv("NOCTRA_KEYSTORE")
        if (!keystore.isNullOrBlank()) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("NOCTRA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NOCTRA_KEY_ALIAS")
                keyPassword = System.getenv("NOCTRA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    splits {
        // One APK per ABI plus a universal one; the updater prefers "universal".
        abi {
            isEnable = true
            reset()
            include(*abis.toTypedArray())
            isUniversalApk = true
        }
    }

    sourceSets["main"].apply {
        jniLibs.srcDir(rustJniLibs)
        java.srcDir(uniffiKotlin)
        assets.srcDir(changelogAssets)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // Unit tests run on the JVM, where Android classes are stubs: let those return
        // defaults (0, null, false) instead of throwing, so view models can be built.
        unitTests.isReturnDefaultValues = true
        // Robolectric reads the app's resources and assets (bundled themes) in screenshot tests.
        unitTests.isIncludeAndroidResources = true
    }

    packaging {
        jniLibs.useLegacyPackaging = false // store .so uncompressed and page-aligned
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // OSGi manifests that OkHttp's extras and jspecify (Jsoup) both carry; Android doesn't use them.
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        resources.excludes += "OSGI-INF/**"
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// Screenshot tests only run when asked: gradle :app:testDebugUnitTest -Pnoctra.screenshots=true
// They write the README's pictures to docs/images/screenshots/.
tasks.withType<Test>().configureEach {
    val screenshots = (findProperty("noctra.screenshots") as String?) == "true"
    systemProperty("noctra.screenshots", screenshots.toString())
    systemProperty("noctra.screenshotDir", rustRoot.resolve("docs/images/screenshots").absolutePath)
    systemProperty("roborazzi.test.record", "true")
    if (screenshots) outputs.upToDateWhen { false } else filter { excludeTestsMatching("app.noctra.screenshots.*") }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.biometric)
    implementation(libs.glance.appwidget)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.zxing.android)

    // Mihon extensions: they are built against these and use the app's copies.
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.kotlinx.serialization.json.okio)
    implementation(libs.okhttp)
    implementation(libs.okhttp.brotli)
    implementation(libs.okhttp.zstd)
    implementation(libs.jsoup)
    implementation(libs.injekt)
    implementation(libs.quickjs)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.appcompat)

    // UniFFI's Kotlin bindings call into the Rust library through JNA.
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.work.testing)
    debugImplementation(libs.compose.ui.test.manifest)
}
