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
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.compose.backhandler)
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "com.mediacutter.desktop.MainKt"

        // ProGuard's optimisation can write stack map frames that don't match the code it changed
        // in large Compose functions: the JVM then throws VerifyError when that screen first opens.
        buildTypes.release.proguard {
            optimize.set(false)
        }

        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "media-cutter"
            packageVersion = "0.1.0"
            description = "Cuts videos and animated images frame by frame"
            // jpackage writes the Maintainer field as "<vendor> <debMaintainer>".
            vendor = "Sigura"
            linux {
                debMaintainer = "adudnik@gmail.com"
                debPackageVersion = "0.1.0"
                menuGroup = "AudioVideo"
                appCategory = "video"
                shortcut = true
            }
        }
    }
}

// jpackage's menu entry starts the app without the files it is opened with, and its file
// associations redefine system types such as image/png, so the .deb gets packaging/media-cutter.desktop
// in its place: it lists the types the app opens and passes every file (%F), so several open in
// Combine. jpackage has no way to take it (Compose empties its resource folder), so the finished
// package is unpacked, given the entry and packed again with the dpkg-deb jpackage itself uses.
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>()
    .matching { it.name.endsWith("Deb") }
    .configureEach {
        val entry = layout.projectDirectory.file("packaging/media-cutter.desktop").asFile
        val out = destinationDir
        val work = layout.buildDirectory.dir("tmp/deb-entry").get().asFile
        inputs.file(entry)
        doLast {
            val deb = out.get().asFile.listFiles { f -> f.extension == "deb" }!!.maxBy { it.lastModified() }
            work.deleteRecursively()
            fun run(vararg cmd: String) {
                val p = ProcessBuilder(*cmd).inheritIO().start()
                check(p.waitFor() == 0) { "${cmd.joinToString(" ")} failed" }
            }
            run("dpkg-deb", "-R", deb.path, work.path)
            val target = work.walkTopDown().single { it.name.endsWith(".desktop") && it.parentFile.name == "lib" }
            entry.copyTo(target, overwrite = true)
            run("fakeroot", "dpkg-deb", "-b", work.path, deb.path)
            work.deleteRecursively()
        }
    }
