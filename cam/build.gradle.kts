// OrcaHandy Cam (issue #45): turns a spare phone into the printer's camera. Its servers and
// pairing live in :cam-core; this module is the Android app around them (Camera2, the encoder,
// the foreground service and the screens).
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.skye.orcahandy.cam"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "dev.skye.orcahandy.cam"
        // Camera2 goes back to Android 5, but Compose (material3 1.5) now needs Android 7.
        minSdk = 24
        // Spare phones are ARM, old ones 32-bit: WebRTC's native code for those only (not emulators').
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        targetSdk = 36
        // As the app's, which hands the Cam to the spare phone: a newer one installs over an older.
        versionCode = 10300
        versionName = "1.3.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":cam-core"))
    // The printer relay (Option 2): OrcaHandy's own printer camera client and printer
    // discovery. `core` needs Android 9; Cam still installs from Android 7 (the manifest overrides the
    // check) and only the relay, which checks the version itself, needs it.
    implementation(project(":core"))

    // The same Compose and AndroidX versions as OrcaHandy itself.
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Remote cameras (peer to peer and relays): Google's libwebrtc as GetStream packages it, Apache 2.0.
    implementation("io.getstream:stream-webrtc-android:1.3.10")

    // Draws the pairing QR code (encoding only; Apache 2.0).
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}
