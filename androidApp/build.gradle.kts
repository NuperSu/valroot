import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
// Release builds use the pinned key by default. Distributors can request an unsigned APK for their own signing.
val signingChoice: String? = providers.gradleProperty("valroot.signing").orNull
val debugSignedRelease = signingChoice == "debug"
val unsignedRelease = signingChoice == "unsigned"
val releaseSigning = file(signingChoice ?: (System.getProperty("user.home") + "/.config/valroot-release/signing.properties"))

// The certificate installed copies are signed with; any other key could not update them without erasing their data.
val pinnedCertificate = file("release-certificate.sha256").readText().trim().lowercase()

/** The release key's properties when they name a key with the pinned certificate; otherwise [releaseSigningProblem] says why not. */
var releaseKey: Properties? = null
val releaseSigningProblem: String? =
    when {
        debugSignedRelease || unsignedRelease -> null
        !releaseSigning.isFile -> "no release signing configuration at $releaseSigning"
        else -> {
            val values = Properties().apply { releaseSigning.inputStream().use { load(it) } }
            val missing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").filter { values.getProperty(it).isNullOrBlank() }
            val store = values.getProperty("storeFile")?.let { file(it) }
            when {
                missing.isNotEmpty() -> "$releaseSigning has no ${missing.joinToString()}"
                store == null || !store.isFile -> "the keystore $store does not exist"
                else -> {
                    // A wrong password fails only release builds, like any other problem with the key.
                    val keyStore =
                        runCatching {
                            KeyStore.getInstance(
                                store,
                                values.getProperty("storePassword").toCharArray(),
                            )
                        }.getOrNull()
                    val digest =
                        keyStore
                            ?.getCertificate(values.getProperty("keyAlias"))
                            ?.encoded
                            ?.let { MessageDigest.getInstance("SHA-256").digest(it) }
                            ?.joinToString("") { "%02x".format(it) }
                    when {
                        keyStore == null -> "the keystore $store could not be opened with its storePassword"
                        digest == null -> "the keystore $store has no key ${values.getProperty("keyAlias")}"
                        digest == pinnedCertificate -> null.also { releaseKey = values }
                        else -> "the release key's certificate $digest is not the one in release-certificate.sha256"
                    }
                }
            }
        }
    }
if (debugSignedRelease) {
    logger.warn(
        "Valroot: release builds are signed with the debug key (-Pvalroot.signing=debug); never install one over a release copy",
    )
}

android {
    namespace = "io.valroot.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.valroot.android"
        minSdk = 26
        targetSdk = 37
        versionCode = 4
        versionName = "1.2.0"
        testInstrumentationRunner = "io.valroot.android.ReliabilityInstrumentation"
    }
    androidResources {
        // Valroot's UI is English-only; drop unused AndroidX/Material3 locale tables from resources.arsc.
        localeFilters += "en"
    }
    packaging {
        resources {
            excludes +=
                setOf(
                    "DebugProbesKt.bin",
                    "**/*.kotlin_builtins",
                    "META-INF/*.version",
                    "META-INF/androidx/**/LICENSE.txt",
                )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }
    sourceSets.getByName("androidTest").kotlin.srcDir(rootProject.file("testSupport/src/main/kotlin"))
    releaseKey?.let { values ->
        signingConfigs.create("release") {
            storeFile = file(values.getProperty("storeFile"))
            storePassword = values.getProperty("storePassword")
            keyAlias = values.getProperty("keyAlias")
            keyPassword = values.getProperty("keyPassword")
        }
    }
    buildTypes {
        // Native libraries are stored uncompressed, one copy per CPU type, so each type costs about 2.7 MB of app size.
        // Release builds carry only arm64 (current phones); debug and test builds add x86_64 for the emulator.
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            ndk { abiFilters += "arm64-v8a" }
            // R8 removes Compose's debug overhead; without it the UI runs several times slower than shipped builds.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (debugSignedRelease) signingConfigs.getByName("debug") else signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    lint {
        warningsAsErrors = true
        // The release targets phones only; ChromeOS's x86_64 laptops are not supported.
        disable += "ChromeOsAbiSupport"
    }
}
val releaseSigningFailure =
    releaseSigningProblem?.let {
        "Valroot release signing: $it. Configure the release key (docs/release.md), use -Pvalroot.signing=unsigned " +
            "for independent signing, or use -Pvalroot.signing=debug for local checks."
    }
if (debugSignedRelease) {
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { it.outputFileName.set("androidApp-release-debug-signed.apk") }
    }
}
// The check runs first in every release build, before the slow shrinking step.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val failure = releaseSigningFailure
    if (failure != null) doFirst { throw GradleException(failure) }
}
dependencies {
    androidTestImplementation(libs.kotlinx.serialization.json)
    implementation(project(":core"))
    implementation(project(":sharedUi"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.material3)
    implementation(libs.androidx.work)
}
