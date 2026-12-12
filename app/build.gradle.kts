plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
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
    compileSdk = 35

    defaultConfig {
        applicationId = "com.running.tracker"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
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
        getByName("debug") {
            signingConfigs.findByName("shared")?.let { signingConfig = it }
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("shared") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
