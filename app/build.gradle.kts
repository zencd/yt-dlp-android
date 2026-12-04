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

// Release signing credentials come from local.properties (gitignored) or
// RELEASE_* environment variables. Never commit the keystore or passwords.
val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.isFile) {
        localPropertiesFile.inputStream().use { load(it) }
    }
}

fun signingValue(envName: String, propertyName: String): String? =
    System.getenv(envName)?.takeIf { it.isNotBlank() }
        ?: localProperties.getProperty(propertyName)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("RELEASE_STORE_FILE", "release.storeFile")
val releaseStorePassword = signingValue("RELEASE_STORE_PASSWORD", "release.storePassword")
val releaseKeyAlias = signingValue("RELEASE_KEY_ALIAS", "release.keyAlias")
val releaseKeyPassword = signingValue("RELEASE_KEY_PASSWORD", "release.keyPassword")
val releaseSigningValues = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
)
require(releaseSigningValues.all { it == null } || releaseSigningValues.all { it != null }) {
    "Release signing is partially configured. Set all four RELEASE_* environment " +
        "variables or all four release.* properties in local.properties."
}
val hasReleaseSigning = releaseSigningValues.all { it != null }
if (hasReleaseSigning) {
    val storeFile = rootProject.file(releaseStoreFile!!)
    require(storeFile.isFile) { "Release keystore not found: $storeFile" }
}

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

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
