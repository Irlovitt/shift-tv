plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.irlovitt.shifttv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.irlovitt.shifttv"
        // Fire OS 7 is API 28; Fire OS 8 is API 30; Fire OS 14 is API 34.
        minSdk = 28
        targetSdk = 34
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
    }

    // Published builds are signed with Shift TV's private key, which CI reads from the
    // SHIFTTV_KEYSTORE and SHIFTTV_KEYSTORE_PASSWORD secrets; it is never in the repo. Builds
    // without it (your own machine, pull requests) use Android's debug key and can't update a
    // published install.
    val releaseKey = System.getenv("SHIFTTV_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (releaseKey != null) create("shifttv") {
            storeFile = releaseKey
            storePassword = System.getenv("SHIFTTV_KEYSTORE_PASSWORD")
            keyAlias = "shifttv"
            keyPassword = System.getenv("SHIFTTV_KEYSTORE_PASSWORD")
        }
    }
    val signing = if (releaseKey != null) signingConfigs.getByName("shifttv") else signingConfigs.getByName("debug")

    buildTypes {
        debug {
            signingConfig = signing
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signing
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
