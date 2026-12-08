plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.musewatch"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.musewatch"
        minSdk = 33 // Wear OS 4+: Galaxy Watch4 and newer once updated
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // libmuse_wakeword.so is opened by path from Python (ctypes), so it must be a real file.
    packaging { jniLibs { useLegacyPackaging = true } }
}

chaquopy {
    defaultConfig {
        version = "3.11" // the newest Chaquopy Python that still ships 32-bit ARM, which many Galaxy Watches run
        pip {
            // The Muse Gadget SDK's own dependencies (linux/pyproject.toml), plus CA roots for Android.
            install("cryptography")
            install("websockets==15.0.1")
            install("certifi")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    // Watch-face complication and tile: shortcuts that open Muse listening.
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")
    implementation("androidx.wear.tiles:tiles:1.4.1")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("com.google.guava:guava:33.3.1-android") // tiles answer with ListenableFuture
}
