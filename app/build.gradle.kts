plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.orubus.exwa"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.orubus.exwa"
        minSdk = 26
        testInstrumentationRunner = "app.orubus.exwa.HistoryChecks"
        targetSdk = 35
        versionCode = 74
        versionName = "0.3.34"
        manifestPlaceholders["appLabel"] = "exwa"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    // two identities on the phone: "exwa" keeps the original package (and
    // the OTA channel), "whatsapp" is a fresh package id — a brand-new
    // identity on a device whose per-package state went sick
    flavorDimensions += "identity"
    productFlavors {
        create("exwa") {
            dimension = "identity"
        }
        create("whatsapp") {
            dimension = "identity"
            applicationId = "app.orubus.whatsapp"
            manifestPlaceholders["appLabel"] = "exwa2"
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH") ?: "../keystore/exwa-release.jks"
            val ksFile = file(ksPath)
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "exwa"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
                    ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            applicationIdSuffix = if (providers.gradleProperty("isolatedChecks").isPresent) ".checks64" else ".debug"
            manifestPlaceholders["appLabel"] = "exwa Lab"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(files("libs/duckai-0.5.0-orubus.aar"))
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("com.alphacephei:vosk-android:0.3.75")
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("org.jcodec:jcodec:0.2.5")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")

    // Orubus UI — the house graphics library (liquid glass, motion, brutal ink)
    implementation("com.github.orubus-dev.orubus-graphics-ui:orubus-ui:v0.3.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.4")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.airbnb.android:lottie-compose:6.5.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
