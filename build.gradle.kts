plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
    id("org.jetbrains.kotlin.jvm") version "1.9.24" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "1.9.24" apply false
    // Compose on the desktop. 1.6.11 is the release paired with Kotlin 1.9.24, the compiler the
    // app already uses, so the two modules are compiled by one toolchain rather than two.
    id("org.jetbrains.compose") version "1.6.11" apply false
}

/**
 * Release version shared by the phone, the desk and the release files.
 *
 * The base in gradle.properties is the major.minor line (1.2), and the patch counts commits after
 * the 1.2.0 anchor: the anchor commit is 1.2.0 and each later commit is 1.2.1, 1.2.2 ...
 * versionCode stays 1 + the commit count, so Android accepts every newer APK. Keeping the anchor
 * in gradle.properties lets CI write the same string into the release and installer names.
 */
val buildCount: Int = runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
        .standardOutput.asText.get().trim().toInt()
}.getOrDefault(1)
val appVersionBase: String = providers.gradleProperty("appVersionBase").getOrElse("1.2")
val appVersionAnchor: Int = providers.gradleProperty("appVersionAnchorCount").getOrElse("0").toInt()
val releaseVersion = "$appVersionBase.${(buildCount - appVersionAnchor).coerceAtLeast(0)}"

extra["releaseVersion"] = releaseVersion
