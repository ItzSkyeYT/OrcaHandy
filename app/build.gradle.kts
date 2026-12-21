import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.skye.orcahandy.app"
    // Compose 1.13 needs the Android 17 QPR platform (37.1+).
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "dev.skye.orcahandy"
        // 28 (Android 9): the bundled x86-64 emulator needs Bionic's iconv.
        minSdk = 28
        // Bambu's emulator only runs on arm64 phones; x86_64 for the test emulator. Native code
        // (WebRTC) for those two only. A release is for phones: -Porcahandy.abis=arm64-v8a.
        ndk { abiFilters += providers.gradleProperty("orcahandy.abis").orNull?.split(',') ?: listOf("arm64-v8a", "x86_64") }
        targetSdk = 36
        // major * 10000 + minor * 100 + patch, so every release counts up.
        versionCode = 10300
        versionName = "1.3.0"

        // -Porcahandy.applicationIdSuffix=.g3 installs a test build next to
        // any other OrcaHandy build on the phone instead of replacing it.
        val idSuffix = providers.gradleProperty("orcahandy.applicationIdSuffix").orNull
        if (idSuffix != null) applicationIdSuffix = idSuffix
        manifestPlaceholders["appLabel"] =
            if (idSuffix != null) "OrcaHandy (${idSuffix.trimStart('.')} test)" else "OrcaHandy"
    }

    // The x86-64 emulator (qemu-x86_64, shipped as libqemu_x86_64.so) and the
    // guest files are build outputs staged outside the repository by
    // tools/android/stage_emulator.sh. Without -Porcahandy.emulatorDir the app
    // builds without them and only the fake gateway is available.
    val emulatorDir = providers.gradleProperty("orcahandy.emulatorDir").orNull
    if (emulatorDir != null) {
        sourceSets.getByName("main") {
            jniLibs.srcDir("$emulatorDir/jniLibs")
            assets.srcDir("$emulatorDir/assets")
        }
    }

    // The slicing engine: native/slicer's static x86-64 build, staged outside the
    // repository by tools/slicer/stage_slicer.sh as jniLibs/<abi>/liborcahandy_slicer.so. x86-64
    // devices run it directly; arm64 phones run it under the emulator above. Without
    // -Porcahandy.slicerDir the Slicer tab says the build has no engine.
    val slicerDir = providers.gradleProperty("orcahandy.slicerDir").orNull
    if (slicerDir != null) {
        sourceSets.getByName("main") {
            jniLibs.srcDir("$slicerDir/jniLibs")
        }
    }

    packaging {
        jniLibs {
            // Extract native libraries to nativeLibraryDir: the emulator is an
            // executable, and apps may only start executables from there.
            useLegacyPackaging = true
            // Already stripped, and an x86-64 program in the arm64 folder (QEMU runs it there).
            keepDebugSymbols += "**/liborcahandy_slicer.so"
            keepDebugSymbols += "**/libengine_malloc.so"
        }
    }

    // Release signing comes from a properties file kept outside the repository
    // (storeFile, storePassword, keyAlias, keyPassword), named with
    // -Porcahandy.signing=<file>. Without it, release builds stay unsigned.
    val signingFile = providers.gradleProperty("orcahandy.signing").orNull?.let(::file)
    val releaseSigning = signingFile?.takeIf { it.isFile }?.let { propertiesFile ->
        val props = Properties().apply { propertiesFile.inputStream().use(::load) }
        signingConfigs.create("release") {
            storeFile = file(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    }

    // Every screen drawn to a picture without a phone, upright and on its side:
    // -Porcahandy.look=<folder for Android's own code, 200 MB>, then app/build/look/*.png. Not part of other builds.
    val look = providers.gradleProperty("orcahandy.look").orNull
    if (look != null) {
        sourceSets.getByName("test") { kotlin.srcDir("src/look/java") }
        testOptions.unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2500m"
                it.systemProperty("user.home", look)
                it.systemProperty("roborazzi.test.record", "true")
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.systemProperty("look.only", providers.gradleProperty("orcahandy.look.only").getOrElse(""))
                it.systemProperty("look.shapes", providers.gradleProperty("orcahandy.look.shapes").getOrElse("land,port"))
                it.outputs.upToDateWhen { false }
                it.testLogging.showStandardStreams = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            releaseSigning?.let { signingConfig = it }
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
    implementation(project(":core"))
    // OrcaHandy Cam's pairing link, read when it is pasted as a camera's address.
    implementation(project(":cam-core"))

    // One BOM keeps every Compose artifact on matching versions
    // (2026.12.00: Compose 1.13.1, Material 3 1.5.0 with the Expressive APIs).
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Every animation as smooth as it can be. A sideloaded app gets no baseline profile from the Play Store: this
    // installs Compose's own and OrcaHandy's (src/main/baseline-prof.txt) so ART compiles them ahead of time
    // instead of interpreting the screens' code the first times they run.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Injects the sign-in page bridge before the page's own scripts.
    implementation("androidx.webkit:webkit:1.14.0")

    // Remote cameras (peer to peer and relays): Google's libwebrtc as GetStream packages it, Apache 2.0.
    implementation("io.getstream:stream-webrtc-android:1.3.10")

    // OrcaHandy's own scanner for OrcaHandy Cam's pairing code, besides the phone's camera app.
    implementation("androidx.camera:camera-camera2:1.5.1")
    implementation("androidx.camera:camera-lifecycle:1.5.1")
    implementation("androidx.camera:camera-view:1.5.1")
    implementation("com.google.zxing:core:3.5.3")
    // Reading the text on a spool's label: Google ML Kit's on-device Latin text model,
    // bundled in the app so it works without Google Play services; nothing leaves the phone.
    implementation("com.google.mlkit:text-recognition:16.0.1")

    testImplementation("junit:junit:4.13.2")
    if (providers.gradleProperty("orcahandy.look").isPresent) {
        testImplementation("org.robolectric:robolectric:4.18.1")
        testImplementation("io.github.takahirom.roborazzi:roborazzi:1.82.0")
    }
}

// OrcaHandy hands OrcaHandy Cam to the spare phone itself: the Cam APK built alongside goes in
// the assets as cam/orcahandy-cam.apk, served to the other phone by the "Get OrcaHandy Cam" screen.
abstract class CopyCamApk : DefaultTask() {
    @get:InputFile
    abstract val apk: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = outputDir.get().dir("cam").asFile.apply { mkdirs() }
        apk.get().asFile.copyTo(target.resolve("orcahandy-cam.apk"), overwrite = true)
    }
}

androidComponents {
    onVariants { variant ->
        val copy = tasks.register<CopyCamApk>("${variant.name}CamApk") {
            dependsOn(":cam:assembleDebug")
            apk.set(rootProject.layout.projectDirectory.file("cam/build/outputs/apk/debug/cam-debug.apk"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(copy, CopyCamApk::outputDir)
    }
}
