plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.xantildev.paneltest"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.xantildev.paneltest"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
