plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}
kotlin { jvmToolchain(25) }
dependencies {
    implementation(project(":core"))
    implementation(project(":sharedUi"))
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)
    // Windows data protection (DPAPI) and the macOS keychain for the privacy-lock verifier.
    implementation(libs.jna.platform)
    testImplementation(kotlin("test"))
}
compose.desktop {
    application {
        mainClass = "io.valroot.desktop.MainKt"
        // The bundled SQLite and libsecp256k1 load native libraries; allow it so newer JDKs do not warn about restricted methods.
        jvmArgs += "--enable-native-access=ALL-UNNAMED"
        nativeDistributions {
            // A self-contained folder with its own Java runtime; `createDistributable` builds it. Each installer is built on
            // its own system: the AppImage and Deb (which needs dpkg) on Linux, the DMG on macOS, the MSI on Windows.
            targetFormats(
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.AppImage,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Dmg,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi,
            )
            modules("java.instrument", "jdk.unsupported", "java.net.http")
            packageName = "Valroot"
            packageVersion = "1.0.0"
            description = "Local-first, watch-only crypto portfolio tracker"
            vendor = "NuperSu"
            linux { iconFile.set(project.file("valroot-icon.png")) }
            macOS {
                bundleID = "io.valroot.desktop"
                dockName = "Valroot"
                // The bundled secp256k1 library (Bitcoin keys) is built for macOS 26; every Mac with Apple silicon can run it.
                minimumSystemVersion = "26.0"
                iconFile.set(project.file("valroot-icon.icns"))
            }
            windows {
                // Never change it: Windows Installer recognizes later versions as upgrades of this product by this ID.
                upgradeUuid = "07683d7f-d4ab-47a9-a87b-9ea40334633e"
                menuGroup = "Valroot"
                perUserInstall = true
                shortcut = true
                iconFile.set(project.file("valroot-icon.ico"))
            }
        }
    }
}

// Dependency signatures describe their original archives; the merged distribution has its own contents.
tasks.withType<org.gradle.jvm.tasks.Jar>().configureEach {
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "META-INF/*.EC", "META-INF/SIG-*")
}
