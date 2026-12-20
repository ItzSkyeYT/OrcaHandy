// The shared core alone, for iOS (and Linux) builds without the Android SDK: a Mac builds this.
// usage (from the repository root): ./gradlew -p tools/ios-check iosX64Test     Made 12 Dec 2026.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
rootProject.name = "orcahandy-ios-check"
