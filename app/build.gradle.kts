plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kover)
}

// version.txt is written by release-please (see CONTRIBUTING.md#releases).
val appVersion = providers.fileContents(rootProject.layout.projectDirectory.file("version.txt")).asText.get().trim()

// Android only installs an update whose versionCode is higher: 1.4.2 → 10402 (minor and patch stay below 100).
val appVersionCode = appVersion.split(".").map(String::toInt).let { (major, minor, patch) ->
    (major * 10_000 + minor * 100 + patch).coerceAtLeast(1)
}

// Set by the release workflow, which decodes the LUMEN_KEYSTORE_B64 secret to a file.
val releaseKeystore = providers.environmentVariable("LUMEN_KEYSTORE_FILE")

android {
    namespace = "app.lumen.assistant"
    // 37.2: what the current AndroidX and Compose libraries are compiled against. targetSdk stays the tested one.
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "app.lumen.assistant"
        minSdk = 31
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        // Committed on purpose (a debug key protects nothing): every debug APK, from CI or a laptop,
        // carries the same signature and installs over the previous one.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            // The keystore itself is the secret; its password only exists because PKCS12 wants one.
            storeFile = releaseKeystore.map { file(it) }.orNull
            storePassword = "lumen-release"
            keyAlias = "lumen"
            keyPassword = "lumen-release"
        }
    }

    buildTypes {
        debug {
            // Installs next to the released app, so a pull request can be tried without losing it.
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the release keystore (a laptop, a pull request) the APK is debug-signed:
            // it builds and runs, but cannot update an installed release.
            signingConfig = signingConfigs.getByName(if (releaseKeystore.isPresent) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.savedstate)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlin.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
