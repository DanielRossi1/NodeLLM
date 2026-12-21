import java.util.Base64

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

fun decodeKeystore(base64: String): File {
    val target = layout.buildDirectory.file("release-signing/release.p12").get().asFile
    target.parentFile.mkdirs()
    target.writeBytes(Base64.getMimeDecoder().decode(base64))
    return target
}

// Release signing: CI secrets by env name (KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD), or
// KEYSTORE_FILE for a local PKCS#12 file. Details and the unsigned local option: docs/build-ci.md.
val releaseKeystore: File? = System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() }?.let { file(it) }
    ?: System.getenv("KEYSTORE_BASE64")?.takeIf { it.isNotBlank() }?.let { decodeKeystore(it) }
val releaseSigningReady = releaseKeystore != null &&
    listOf("KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD").all { !System.getenv(it).isNullOrBlank() }
// The NDK pinned in .tools/manifest.json (same one that builds the native libraries). AGP strips release libraries
// only with an NDK it can find, so the pin is what makes the release .so files stripped.
val ndkPin: String = ((groovy.json.JsonSlurper().parseText(rootProject.file("../.tools/manifest.json").readText()) as Map<*, *>)
    .get("ndk") as Map<*, *>).get("version") as String
val allowUnsignedRelease = providers.gradleProperty("nodellm.allowUnsignedRelease").orNull == "true"

android {
    namespace = "nodellm.android"
    compileSdk = 35
    ndkVersion = ndkPin
    defaultConfig {
        applicationId = "nodellm.android"
        minSdk = 26
        targetSdk = 35
        // The CI sign step reads this literal; -Pnodellm.versionName / -Pnodellm.versionCode override it below.
        versionCode = providers.gradleProperty("nodellm.versionCode").map { it.toInt() }.getOrElse(1)
        versionName = "1.4.0"
        testInstrumentationRunner = providers.gradleProperty("nodellm.testRunner")
            .getOrElse("nodellm.android.SmokeInstrumentation")
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("../.tools/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            storeFile = releaseKeystore
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }
    // Release is not debuggable, so WebView DevTools stay closed. R8 stays off (see docs/build-ci.md).
    // Without release secrets the release APK is unsigned and only built with -Pnodellm.allowUnsignedRelease=true.
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = if (releaseSigningReady) signingConfigs.getByName("release") else null
        }
    }
    sourceSets.getByName("main") {
        java.srcDirs("../../core/src/main/kotlin", "../../gateway/src/main/kotlin")
        assets.srcDirs("../../web", "../../build/android-assets")
        jniLibs.srcDirs("../../build/native-libs")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        jniLibs.useLegacyPackaging = false
        // Bouncy Castle's JVM OSGi manifests are not used by Android.
        resources.excludes += "META-INF/versions/**/OSGI-INF/MANIFEST.MF"
        resources.merges += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
    }
}

androidComponents {
    // Debug keeps its native symbols for diagnosis; release strips them (see ndkPin above).
    onVariants(selector().withBuildType("debug")) { variant -> variant.packaging.jniLibs.keepDebugSymbols.add("**/*.so") }
    // storage-bench is a debug-only diagnostic; release APKs do not ship it.
    onVariants(selector().withBuildType("release")) { variant ->
        variant.packaging.jniLibs.excludes.add("**/libstorage-bench.so")
        providers.gradleProperty("nodellm.versionName").orNull?.let { name -> variant.outputs.forEach { it.versionName.set(name) } }
    }
}

// A release build without signing secrets fails here, before any task runs, unless the unsigned opt-in is given.
gradle.taskGraph.whenReady {
    val appPath = project.path
    val releaseRequested = allTasks.any { it.project.path == appPath && it.name.contains("Release") }
    if (releaseRequested && !releaseSigningReady && !allowUnsignedRelease) {
        throw GradleException(
            "Release build needs signing: set KEYSTORE_BASE64 (or KEYSTORE_FILE), KEYSTORE_PASSWORD, KEY_ALIAS and " +
                "KEY_PASSWORD, or pass -Pnodellm.allowUnsignedRelease=true for an unsigned local size check. See docs/build-ci.md."
        )
    }
}

dependencies {
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.86")
    // PDF text extraction for attachments (Apache License 2.0), authorized by the user on 14 Oct 2026.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") { exclude(group = "org.bouncycastle") } // same classes from bcprov 1.86 above
}
