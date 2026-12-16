import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * The command centre on the desk.
 *
 * It is a plain JVM application, not an Android one: a board on a USB cable, a mains supply and
 * a screen that is always on belong on a desk, and the phone is what you carry. Both ends speak
 * one protocol - the sweep plans and the console parser come from `:shared` - so the desk never
 * reads a board differently from the handset.
 */
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
}

// The phone, the desk and the release files share one version, computed in the root build script.
val releaseVersion = rootProject.extra["releaseVersion"] as String

dependencies {
    implementation(project(":shared"))

    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    // Compose Desktop draws on the AWT event thread; this puts Dispatchers.Main on it.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")

    // The JVM has no serial port API at all, and a board's console is a serial port: this is the
    // one dependency the desk cannot be written without.
    implementation("com.fazecast:jSerialComm:2.11.0")

    // The phone's peer link is a BLE GATT service and the JVM has no Bluetooth API at all: this
    // binding carries SimpleBLE's WinRT backend, which is the one way a desk-side app can scan,
    // connect and subscribe on Windows. It is BUSL-1.1 (free for non-commercial use; each release
    // becomes GPLv3 four years on), so that licence, not this project's, governs shipping it.
    implementation("org.simpleble:simplejavable:1.4.0")

    // A drive crosses the peer link as the phone's own session JSON, so the desk needs the same
    // serializer to read it back. `:shared` keeps its copy private, and a desk that invented its own
    // reader would drift from the recorder the first time a field was added.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")

    // `:shared` fetches on OkHttp but does not export it, so the desk names the client type it
    // hands to the satellite and aircraft feeds itself.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
}

tasks.withType<Test>().configureEach {
    useJUnit()
}

compose.desktop {
    application {
        mainClass = "dev.skyward.rf.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Dmg, TargetFormat.Deb)
            packageName = "SignalIntelGo"
            packageVersion = releaseVersion
            description = "Signal IntelGo command centre: sensor boards, sweeps and sessions"
            // The app's own mark in the installer, on the shortcut, in the taskbar and on the
            // desktop entry. Without it jpackage stamps the Compose default on an otherwise
            // branded product, which is what "the desk has no icon" looked like. macOS keeps the
            // default: an .icns cannot be produced here, and a wrong-shaped file fails packaging
            // rather than falling back to one.
            windows {
                iconFile.set(project.file("icons/app.ico"))
            }
            linux {
                iconFile.set(project.file("icons/app.png"))
            }
        }
    }
}
