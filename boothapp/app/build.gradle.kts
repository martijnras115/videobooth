plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "nl.videobooth.booth"
    compileSdk = 34
    defaultConfig {
        applicationId = "nl.videobooth.booth"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }
    // Vaste sleutel, zodat elke nieuwe versie over de vorige heen installeert
    // (een device owner app kun je niet zomaar verwijderen).
    signingConfigs {
        create("booth") {
            storeFile = rootProject.file("booth.keystore")
            storePassword = "videobooth"
            keyAlias = "booth"
            keyPassword = "videobooth"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("booth") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("booth")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Lint haalt bij elke build extra pakketten van Maven Central; dat liep vast op rate limits (HTTP 429).
    lint { checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
}
