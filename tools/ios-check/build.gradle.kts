// core/src/commonMain and commonTest (and iosMain, iosTest on a Mac) compiled for the iOS simulator (iosX64 on an Intel Mac) and, on Linux,
// for linuxX64; the same dependencies as core/build.gradle.kts. Nothing here is used by the Android build.
plugins {
    kotlin("multiplatform") version "2.4.20"
}

kotlin {
    if (System.getProperty("os.name").startsWith("Mac")) {
        iosX64()
        iosSimulatorArm64()
    } else {
        linuxX64()
    }
    sourceSets {
        commonMain {
            kotlin.srcDir("../../core/src/commonMain/kotlin")
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                api("org.jetbrains.kotlinx:kotlinx-io-core:0.8.0")
                implementation("org.jetbrains.kotlinx:atomicfu:0.29.0")
            }
        }
        commonTest {
            kotlin.srcDir("../../core/src/commonTest/kotlin")
            dependencies {
                implementation(kotlin("test"))
            }
        }
        // Apple-only code (the Network framework connection), on the Mac only. Kotlin makes iosMain and iosTest
        // after this block runs, so this waits for them (findByName here finds nothing).
        matching { it.name == "iosMain" }.configureEach { kotlin.srcDir("../../core/src/iosMain/kotlin") }
        matching { it.name == "iosTest" }.configureEach { kotlin.srcDir("../../core/src/iosTest/kotlin") }
    }
}
