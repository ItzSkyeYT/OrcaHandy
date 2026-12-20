// OrcaHandy for iOS. A standalone build, like
// tools/ios-check: it compiles core's shared code with the app's own, so it needs no Android SDK. Mac only.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "orcahandy-ios-app"
