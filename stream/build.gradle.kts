// Shift's PC game streaming engine: Moonlight's streaming core (GPLv3), built as a library.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.limelight"
    compileSdk = 35
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            ndkBuild {
                arguments("PRODUCT_FLAVOR=nonRoot")
                abiFilters("arm64-v8a", "armeabi-v7a")
            }
        }
    }

    buildFeatures { buildConfig = true }

    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("org.jcodec:jcodec:0.2.5")
    implementation("org.jmdns:jmdns:3.6.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")
}
