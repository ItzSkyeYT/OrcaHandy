// OrcaHandy Cam's shared code: the camera's contract, its RTSP and HTTP servers and
// pairing. Plain Kotlin with no Android calls, so it is tested on the JVM, and minSdk 21
// so OrcaHandy Cam runs on as many old phones as possible.
plugins {
    id("com.android.library")
}

android {
    namespace = "dev.skye.orcahandy.camcore"
    compileSdk = 37

    defaultConfig {
        minSdk = 21
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // WebSockets to the public Nostr relays where OrcaHandy and Cam meet (remote cameras).
    implementation("com.squareup.okhttp3:okhttp:5.1.0")
    testImplementation("junit:junit:4.13.2")
}
