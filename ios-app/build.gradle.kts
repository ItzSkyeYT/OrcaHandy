// OrcaHandy for iOS: one Kotlin/Native executable, no Xcode project. `bundle-and-run.sh` wraps it in an .app with
// Info.plist and starts it in the simulator. Compose Multiplatform 1.10.3 is the last release built for Intel
// simulators (iosX64), which is what an Intel Mac or a macOS VM runs; 1.11 and later ship for Apple silicon only.
plugins {
    kotlin("multiplatform") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

// Android's own screens, compiled here as they are (android-ui-files.txt): one copy of each, edited in the Android app.
val androidUiFiles = file("android-ui-files.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
val syncAndroidUi by tasks.registering(Sync::class) {
    from("../app/src/main/java") { include(androidUiFiles.map { "dev/skye/orcahandy/app/$it" }) }
    // OrcaHandy Cam's pairing link and constants (cam-core, plain Kotlin), which the camera editor reads.
    from("../cam-core/src/main/kotlin") { include("dev/skye/orcahandy/camcore/CamApi.kt", "dev/skye/orcahandy/camcore/CamPairing.kt") }
    into(layout.buildDirectory.dir("androidUi"))
}

// Real iPhones (and Apple-silicon simulators) also got Google's lifecycle klibs (androidx.lifecycle 2.9.4, iosarm64) beside
// JetBrains' 2.9.6, which carry the same classes: the release link stopped at a second ViewModelProvider ("IrClassSymbolImpl
// is already bound", 19 Dec). Google publishes none for Intel simulators, whose builds link: these resolve the same now.
// Only the view models: JetBrains' lifecycle-runtime-compose for these targets is Google's (androidx.lifecycle.compose).
configurations.matching { it.name.startsWith("iosArm64") || it.name.startsWith("iosSimulatorArm64") }.configureEach {
    for (module in listOf("lifecycle-viewmodel", "lifecycle-viewmodel-iosarm64", "lifecycle-viewmodel-iossimulatorarm64",
        "lifecycle-viewmodel-savedstate", "lifecycle-viewmodel-savedstate-iosarm64", "lifecycle-viewmodel-savedstate-iossimulatorarm64")) {
        exclude(group = "androidx.lifecycle", module = module)
    }
}

kotlin {
    // The simulators, and real iPhones (iosArm64) for sideloading: SideStore, AltStore or Sideloadly sign that one with
    // the iPhone owner's Apple ID (ipa-on-mac.sh packs it).
    listOf(iosX64(), iosSimulatorArm64(), iosArm64()).forEach { target ->
        target.binaries.executable {
            baseName = "OrcaHandy"
            entryPoint = "dev.skye.orcahandy.ios.main"
            // The simulator reads an app's entitlements (the Keychain's access group) from this section, as Xcode
            // builds it; an ad-hoc signature that carries them is killed at launch ("Taskgated Invalid Signature").
            // A real iPhone takes them from the signature its owner's tool makes.
            if (target.name != "iosArm64") linkerOpts("-sectcreate", "__TEXT", "__entitlements", file("Simulator.entitlements").absolutePath)
        }
    }
    compilerOptions {
        optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    sourceSets {
        commonMain {
            kotlin.srcDir("../core/src/commonMain/kotlin")
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                api("org.jetbrains.kotlinx:kotlinx-io-core:0.8.0")
                implementation("org.jetbrains.kotlinx:atomicfu:0.29.0")
                implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.7.1")
                implementation("org.jetbrains.compose.runtime:runtime:1.10.3")
                implementation("org.jetbrains.compose.foundation:foundation:1.10.3")
                implementation("org.jetbrains.compose.ui:ui:1.10.3")
                implementation("org.jetbrains.compose.material3:material3:1.10.0-alpha05")
            }
        }
        // Android's screens go in iosMain with their iOS stand-ins (src/iosMain/kotlin/shims), which call Apple's APIs.
        matching { it.name == "iosMain" }.configureEach {
            kotlin.srcDir("../core/src/iosMain/kotlin")
            kotlin.srcDir(syncAndroidUi)
        }
    }
}
