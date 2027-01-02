plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.soundid.saver"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.soundid.saver"
        minSdk = 26
        targetSdk = 35
        versionCode = 18
        versionName = "3.7.0"

        ndk {
            // Optimized for Nothing Phone (3a) Lite (Dimensity 7300 Pro, arm64-v8a) & modern Android phones
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            // Keep bytecode un-minified to avoid R8 stripping Jackson/youtubedl-android reflection classes
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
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
    packaging {
        jniLibs {
            // Required for youtubedl-android to extract native python/ffmpeg executables
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")

    // On-device yt-dlp + FFmpeg (same engine powering Seal & YTDLnis)
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")

    // Native Kotlin/JVM YouTube stream extraction for Music ID (solves JS cipher/n-param without Python)
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")

    // Jetpack Media3 ExoPlayer for smooth in-app video & audio playback
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    // AndroidX Biometric for Fingerprint / Face unlock in Private Vault
    implementation("androidx.biometric:biometric:1.1.0")
}
