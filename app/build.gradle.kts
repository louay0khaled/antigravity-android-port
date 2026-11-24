plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.louay.agyport"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.louay.agyport"
        minSdk = 24
        // targetSdk 28 keeps exec() from the app's files dir working (Android 10+
        // blocks executing binaries from writable app dirs for targetSdk 29+).
        // This app is sideloaded, not distributed via Google Play.
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
}
