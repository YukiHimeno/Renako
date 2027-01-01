import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
        vendor.set(JvmVendorSpec.JETBRAINS)
    }
}

val jbrJavaHome = javaToolchains.launcherFor {
    languageVersion.set(JavaLanguageVersion.of(21))
    vendor.set(JvmVendorSpec.JETBRAINS)
}.map { it.metadata.installationPath.asFile.absolutePath }

dependencies {
    implementation(project(":renako-ui"))
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "renako.desktop.MainKt"
        javaHome = jbrJavaHome.get()
        jvmArgs += listOf(
            "-Dsun.java2d.uiScale.enabled=true",
        )
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.AppImage)
            packageName = "Renako"
            packageVersion = "27.1.21"
            description = "Renako - Local-first CRDT Note-taking App"
            vendor = "Renako"
            includeAllModules = true
            linux {
                iconFile.set(project.file("src/main/resources/icon.png"))
            }
            windows {
                iconFile.set(project.file("src/main/resources/icon.ico"))
                menuGroup = "Renako"
                upgradeUuid = "a63e52d8-8f34-4a9b-83b5-4d94c19a4f12"
            }
        }
    }
}
