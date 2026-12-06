plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.isaiah.kewtransit"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.isaiah.kewtransit"
        minSdk = 22
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { disable += "ExpiredTargetSdkVersion" }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.google.transit:gtfs-realtime-bindings:0.0.4")
}
