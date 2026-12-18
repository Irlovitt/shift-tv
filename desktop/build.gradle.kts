import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.json:json:20240303")
}

compose.desktop {
    application {
        mainClass = "com.irlovitt.shifttv.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "shifttv"
            packageVersion = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
            description = "Shift: turns a PC into a TV media center"
            vendor = "Shift"
            licenseFile.set(rootProject.file("LICENSE"))
            linux {
                shortcut = true
                menuGroup = "AudioVideo"
            }
        }
    }
}
