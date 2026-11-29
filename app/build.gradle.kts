import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

/** The personal Groq key, kept out of git: local.properties or the environment. */
val personalGroqKey = rootProject.file("local.properties")
    .takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }
    ?.getProperty("groq.api.key")
    ?: System.getenv("GROQ_API_KEY").orEmpty()

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * ONNX Runtime for sherpa-onnx's native build: headers and libonnxruntime.so from the same Maven
 * AAR that puts the library into the APK, so what sherpa-onnx is compiled against and what ships
 * cannot drift apart. Unpacked before any CMake task runs.
 */


android {
    namespace = "app.amethyst"
    compileSdk = 35

    defaultConfig {
        // The app is Amber; the code keeps its old namespace (app.amethyst), which nobody sees.
        // Changed with the first release build, which is a fresh install anyway.
        applicationId = "app.amber"
        minSdk = 28
        targetSdk = 35
        versionCode = 61
        versionName = "0.33.0"

        // Personal fork: seeds the Groq server on first launch so the app works without a
        // setup detour. The key stays in local.properties, never in git.
        buildConfigField(
            "String",
            "GROQ_API_KEY",
            "\"${personalGroqKey.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
    }



    /**
     * Release builds come out unsigned and are signed with the release key by
     * tools/sign-release.sh. A local keystore.properties (gitignored: keystore file, alias,
     * both passwords) still signs here, should one ever be wanted.
     */
    val releaseKey = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { file ->
        Properties().apply { file.inputStream().use(::load) }
    }
    signingConfigs {
        if (releaseKey != null) {
            create("release") {
                storeFile = rootProject.file(releaseKey.getProperty("storeFile"))
                storePassword = releaseKey.getProperty("storePassword")
                keyAlias = releaseKey.getProperty("keyAlias")
                keyPassword = releaseKey.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // Not debuggable, compiled ahead of time, shrunk by R8: faster, smaller, and no
            // way to attach a debugger to a process holding microphone and accessibility.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // PNGs as they are in res/: crunching them is a known source of builds that differ
            // between machines, and a release has to come out the same bytes wherever it is
            // rebuilt (README, "Reproducible builds"; tools/check-reproducible.sh).
            isCrunchPngs = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // No dependency metadata in the APK: AGP otherwise adds a block encrypted with Google's key
    // that only Play can read. F-Droid and IzzyOnDroid flag it, and it would stand between our
    // APK and a reproducible build.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    androidResources {
        // The app follows the phone's language: English, and German from values-de. Android 13+
        // also offers this list per app in its settings (the locale config generated from res/,
        // with res/resources.properties naming the default). Only these two: a library's
        // French text next to Amber's English would be a mix nobody asked for.
        generateLocaleConfig = true
        localeFilters += listOf("en", "de")
    }

    buildFeatures {
        compose = true
        // BuildConfig.DEBUG keeps user data out of a release build's logcat (DebugLog).
        buildConfig = true
    }

    // -Pamber.insertTestHook=true puts the debug build's adb insertion hook (src/debug) into a
    // release build, to test on a phone where the accessibility grant belongs to the release
    // app. Such a build is for one device and one test session - never published.
    if (providers.gradleProperty("amber.insertTestHook").orNull == "true") {
        sourceSets.getByName("release") {
            kotlin.srcDir("src/debug/kotlin")
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        // Compressed instead of stored: the APK is installed by hand after a download, where
        // download size matters more than the few MB of extra space the unpacked copy takes
        // on the device.
        dex.useLegacyPackaging = true
        jniLibs.useLegacyPackaging = true
        // libonnxruntime.so reaches the build twice: from the ONNX Runtime AAR (the copy that
        // ships) and as an imported library of the sherpa-onnx CMake project. Both are the same
        // file from the same Maven artifact.
        jniLibs.pickFirsts += "lib/*/libonnxruntime.so"
        // Shipped byte for byte as Microsoft published it (AGP would strip its symbol table), so
        // the APK's copy can be checked against the AAR on Maven Central.
        jniLibs.keepDebugSymbols += "**/libonnxruntime.so"
        // ONNX Runtime's Java binding: Amber reaches ONNX Runtime only through sherpa-onnx.
        jniLibs.excludes += "lib/*/libonnxruntime4j_jni.so"
    }

    testOptions {
        // Robolectric renders with the real resources and native graphics.
        unitTests.isIncludeAndroidResources = true
        // A few hundred pages drawn at 1080 x 2340, the introduction's frames among them: more than the default half gigabyte holds.
        unitTests.all { it.maxHeapSize = "1g" }
    }

    lint {
        // Stage 1 is verified by assembling and running on a device; lint findings are
        // reported in CI but must not block producing an installable APK.
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

/**
 * Tinfoil's attestation verifier, bound from tinfoil-go by tools/build-tinfoil-aar.sh. Not
 * checked in (a binary of several MB, reproducible from a pinned commit), so a fresh checkout
 * has to build it before the app compiles, and again whenever that script changes: an older AAR
 * stays here and gives other bytes. tools/sign-release.sh rebuilds it for every release.
 */

/** LICENSE and NOTICE from the repository root, shipped as assets for the Licenses page. */
val licenseAssets = layout.buildDirectory.dir("generated/licenseAssets")
val copyLicenses by tasks.registering(Copy::class) {
    from(rootProject.file("LICENSE"), rootProject.file("NOTICE"))
    into(licenseAssets)
}
android.sourceSets.getByName("main").assets.srcDir(licenseAssets)



// Checked when the app is built, not when Gradle configures - :core's tests need no AAR.
tasks.named("preBuild") {
    dependsOn(copyLicenses)
    // Personal fork: the Tinfoil attestation AAR is optional now. TinfoilVerifier is a stub,
    // so no Go toolchain or prebuilt AAR is needed to build.
}

dependencies {
    implementation(project(":core"))
    // Used directly (TinfoilVerifier, model downloads), not only through :core's api.
    implementation(libs.okhttp)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
}
