plugins {
    id("com.android.application") version "9.5.3" apply false
    // Kotlin is built into AGP 9; declaring the Compose compiler plugin also sets the Kotlin version (2.5.0).
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
