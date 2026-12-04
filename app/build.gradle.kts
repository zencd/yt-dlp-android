import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

val appVersionFile = file("version.properties")
val appVersionProps = Properties().apply {
    require(appVersionFile.isFile) { "Missing ${appVersionFile.path}" }
    appVersionFile.inputStream().use { load(it) }
}
val appVersionName = appVersionProps.getProperty("versionName")?.trim().orEmpty()
require(Regex("""\d{4}\.\d{2}\.\d{2}""").matches(appVersionName)) {
    "versionName in ${appVersionFile.name} must look like 2026.01.30"
}
val appVersionCode = appVersionName.replace(".", "").toInt()

android {
    namespace = "com.pasza.ytdlp"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pasza.ytdlp"
        minSdk = 29
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        ndk {
            // Target device: OnePlus 13S (Snapdragon 8 Elite) - 64-bit ARM only.
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        // Required so the bundled static ffmpeg executable and Chaquopy native
        // libraries are extracted and can be executed/loaded at runtime.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
        // Must be Python 3.13 on PATH (e.g. Homebrew python@3.13).
        buildPython("python3.13")
        pip {
            // Bundled engine. Version is surfaced in the UI and written to the log.
            install("yt-dlp==2026.11.23")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation(platform("androidx.compose:compose-bom:2025.03.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
