// OrcaHandy's shared core: protocol, models, estimates, spools, stats. Kotlin Multiplatform since 12 Dec 2026,
// for OrcaHandy on iOS. Android uses it as before; the iOS targets compile on a Mac. On
// Linux they are skipped, but commonMain is still checked against Kotlin's common library, so nothing
// Java-only slips into the shared code.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "dev.skye.orcahandy.core"
        compileSdk = 37
        minSdk = 28
        withHostTestBuilder {}.configure {}
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    iosX64()
    iosArm64()
    iosSimulatorArm64()
    // Off unless asked for with -Porcahandy.nativeCheck: a Kotlin/Native build of the shared core on Linux, which
    // runs commonTest natively (the iOS compiler, minus Apple's libraries) without a Mac.
    // Normal builds never declare it, so they never download Kotlin/Native.
    if (providers.gradleProperty("orcahandy.nativeCheck").isPresent) linuxX64()

    sourceSets {
        commonMain.dependencies {
            // Keep in step with the version the app resolves through Compose, so unit
            // tests run against the coroutines runtime that ships in the APK.
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            // A shared IOException; on Android it is java.io.IOException itself, so nothing changes there.
            api("org.jetbrains.kotlinx:kotlinx-io-core:0.8.0")
            // Locks for shared code; on Android they are Java's own synchronized monitors.
            implementation("org.jetbrains.kotlinx:atomicfu:0.29.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        getByName("androidHostTest").dependencies {
            implementation("junit:junit:4.13.2")
            // OrcaHandy Cam's servers, tested with OrcaHandy's own camera clients.
            implementation(project(":cam-core"))
        }
    }
}

// Shared v1 envelope cases, also run by tools/test_adapter_harness.py.
// Declared as an input so editing the fixture re-runs the unit tests.
val protocolFixture = projectDir.resolve("src/androidHostTest/resources/protocol/gateway-v1-envelopes.json")

tasks.withType<Test>().configureEach {
    inputs.file(protocolFixture).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("orcamobile.protocolFixture", protocolFixture.absolutePath)
    // Sliced files to take the 3D model out of, for looking at the result (RebuildLookTest): -Porcahandy.rebuild=<folder>.
    providers.gradleProperty("orcahandy.rebuild").orNull?.let { systemProperty("rebuild", it); outputs.upToDateWhen { false } }
}
