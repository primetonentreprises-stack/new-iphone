// Kotlin for the Android modules is built into the Android Gradle Plugin, so there is no
// kotlin-android plugin. Declaring these two makes every module use the same Kotlin version.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
