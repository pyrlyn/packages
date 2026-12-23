// Adds what each supported host downloads for itself to gradle/verification-metadata.xml, so a refresh on one
// machine does not fail the others. Versions come from the entries the build's own run wrote, so a build that
// needs none of these adds none. Run it from the second refresh step: see README.md, "Dependency verification".
data class HostDownload(val group: String, val name: String, val classifiers: List<String>)

val hostDownloads = listOf(
    // No Linux arm64 entry: Kotlin/Native publishes no compiler for that host.
    HostDownload("org.jetbrains.kotlin", "kotlin-native-prebuilt", listOf("macos-aarch64@tar.gz", "linux-x86_64@tar.gz", "windows-x86_64@zip")),
    HostDownload("org.nodejs", "node", listOf("darwin-arm64@tar.gz", "linux-x64@tar.gz", "linux-arm64@tar.gz", "win-x64@zip", "win-arm64@zip")),
    HostDownload("build.buf", "buf", listOf("osx-aarch_64@exe", "linux-x86_64@exe", "linux-aarch_64@exe", "windows-x86_64@exe", "windows-aarch_64@exe")),
)

// What compose.desktop.currentOs names on each host. Skiko's native runtime comes with it.
val composeHosts = listOf("macos-arm64", "linux-x64", "linux-arm64", "windows-x64", "windows-arm64")

// Only the root build's file counts, and init scripts also run for its included builds.
if (gradle.parent == null) rootProject {
    val metadata = file("gradle/verification-metadata.xml").readText()
    fun versions(group: String, name: String) =
        Regex("""group="$group" name="$name" version="([^"]+)"""").findAll(metadata).map { it.groupValues[1] }.toSet()

    // --write-verification-metadata resolves every resolvable configuration, so declaring these is enough.
    val hosts = configurations.create("verificationHosts") {
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java), "jvm")
        }
    }
    hostDownloads.forEach { download ->
        versions(download.group, download.name).forEach { version ->
            download.classifiers.forEach { dependencies.add(hosts.name, "${download.group}:${download.name}:$version:$it") }
        }
    }
    versions("org.jetbrains.compose.desktop", "desktop-jvm-[a-z0-9-]+").forEach { version ->
        composeHosts.forEach { dependencies.add(hosts.name, "org.jetbrains.compose.desktop:desktop-jvm-$it:$version") }
    }

    repositories {
        mavenCentral()
        google()
        ivy {
            url = uri("https://nodejs.org/dist")
            patternLayout { artifact("v[revision]/[artifact]-v[revision]-[classifier].[ext]") }
            metadataSources { artifact() }
            content { includeModule("org.nodejs", "node") }
        }
    }
}
