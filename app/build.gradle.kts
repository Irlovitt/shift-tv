plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.irlovitt.shift"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.irlovitt.shift"
        // Fire OS 7 is API 28; Fire OS 8 is API 30; Fire OS 14 is API 34.
        minSdk = 28
        targetSdk = 34
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
    }

    signingConfigs {
        // Development key kept in the repo so every build can update the last one
        // on the TV. Replace with a key stored as a GitHub Actions secret before
        // sharing the app with anyone else.
        create("dev") {
            storeFile = rootProject.file("keystore/shift-dev.keystore")
            storePassword = "shiftdev"
            keyAlias = "shiftdev"
            keyPassword = "shiftdev"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("dev")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("dev")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    lint {
        // Lint runs in development, not in the release build; it only adds downloads and flakiness there.
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(project(":shared"))
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.tv:tv-material:1.0.0")
    // Installs Compose's bundled performance profiles so the TV pre-compiles hot code paths.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("com.github.Swordfish90:LibretroDroid:0.14.0")
    implementation("dev.mobile:dadb:2.0.0")
    implementation(project(":stream"))
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-datasource:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("com.hierynomus:smbj:0.15.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
