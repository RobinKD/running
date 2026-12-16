import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version comes from the git tag in the release workflow (-PversionName=1.2.0).
val appVersionName: String = (findProperty("versionName") as String?)?.removePrefix("v") ?: "0.1.0"
// 1.2.3 -> 10203, so every higher version installs over the previous one.
val appVersionCode: Int = appVersionName.split('.', '-')
    .take(3)
    .map { it.toIntOrNull() ?: 0 }
    .let { p -> p.getOrElse(0) { 0 } * 10000 + p.getOrElse(1) { 0 } * 100 + p.getOrElse(2) { 0 } }
    .coerceAtLeast(1)
// "owner/repo" used for update checks. Filled in automatically on GitHub Actions.
val githubRepo: String = (findProperty("githubRepo") as String?) ?: ""

android {
    namespace = "com.running.tracker"
    // Newest AndroidX libraries need the Android 17.1 SDK to compile against.
    // This doesn't change which phones can install the app (minSdk) or its behaviour (targetSdk).
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.running.tracker"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
        // Phones only (ARM): the map engine's native code for x86 emulators would double the APK size.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // The release key comes from environment variables (set by GitHub Actions from secrets).
    // Without them (e.g. building on your computer), the normal debug key is used.
    val keystorePath: String? = System.getenv("RUNNING_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) {
            create("shared") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("RUNNING_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RUNNING_KEY_ALIAS")
                keyPassword = System.getenv("RUNNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        // Test builds install as a separate app ("Running Dev", purple icon) with its own data,
        // so they never replace or touch the stable app.
        getByName("debug") {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            resValue("string", "app_name", "Running Dev")
            resValue("color", "ic_launcher_bg", "#6A1B9A")
            signingConfigs.findByName("shared")?.let { signingConfig = it }
        }
        getByName("release") {
            isMinifyEnabled = false
            resValue("string", "app_name", "Running")
            resValue("color", "ic_launcher_bg", "#00897B")
            signingConfig = signingConfigs.findByName("shared") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true // app name and icon colour differ between Running and Running Dev
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    // One-tap "Turn on location" dialog (falls back to system settings without Google Play services)
    implementation("com.google.android.gms:play-services-location:21.4.0")
    // OpenStreetMap maps (vector tiles from OpenFreeMap, no API key)
    implementation("org.maplibre.gl:android-sdk-opengl:13.6.1")
    // Friends: scan QR codes (Google code scanner, no camera permission), make QR codes, phone-to-phone transfer
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.5.4")
    implementation("com.google.android.gms:play-services-nearby:19.5.1")
    // Health Connect: heart rate, resting heart rate, weight, sleep, HRV; save activities
    implementation("androidx.health.connect:connect-client:1.1.0")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}
