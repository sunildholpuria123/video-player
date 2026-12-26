// Test helper only (not part of the app): grabs audio focus like a phone call or a notification,
// so background playback can be checked with `adb shell am start`. Not included in releases.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.powerplayer.focustest"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.powerplayer.focustest"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
