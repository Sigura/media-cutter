import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
}

compose.desktop {
    application {
        mainClass = "com.mediacutter.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "media-cutter"
            packageVersion = "0.1.0"
            description = "Cuts videos and animated images frame by frame"
            // jpackage writes the Maintainer field as "<vendor> <debMaintainer>".
            vendor = "Sigura"
            linux {
                debMaintainer = "Sigura@users.noreply.github.com"
                debPackageVersion = "0.1.0+" + (project.findProperty("gitHash") as? String ?: "dev")
                menuGroup = "AudioVideo"
                appCategory = "video"
                shortcut = true
            }
        }
    }
}
