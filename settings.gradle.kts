pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Renako"

val hasAndroidSdk: Boolean = run {
    val envHome = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
    if (!envHome.isNullOrBlank() && java.io.File(envHome).exists()) {
        true
    } else {
        val localProps = java.io.File(rootDir, "local.properties")
        localProps.exists() && localProps.readText().contains("sdk.dir=")
    }
}

include(":renako-core")
include(":renako-ui")
include(":app-desktop")
include(":app-web")
if (hasAndroidSdk) {
    include(":app-android")
}
