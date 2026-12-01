// Conan installs of the static C libraries a module links into its klib: the module's `conanfile.txt` and `conan.lock`,
// the profiles in the kit's `conan/`. macOS and Linux take ConanCenter's prebuilt binaries only; for Windows it has
// MSVC ones alone, which K/N's mingw link cannot use, so Conan builds those from the same recipes with K/N's own clang
// and mingw sysroot.
//
// The module sets `conanTargets` (the K/N targets to install for) and `kotlinVersion` before applying this; task
// `conanInstall<Target>` deploys each library to `build/conan/<target>/direct_deploy/<package>/{include,lib}`.
import java.util.Properties
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

val profiles = rootProject.layout.projectDirectory.dir("conan")

@Suppress("UNCHECKED_CAST")
val targets = extra["conanTargets"] as Set<String>
val kotlinVersion = extra["kotlinVersion"] as String
val built = setOf("mingwX64")

val os: String = System.getProperty("os.name")

// K/N's name for this host: its prebuilt's directory and its key in konan.properties.
val konanHost =
    when {
        os.startsWith("Mac") -> "macos-aarch64" to "macos_arm64"
        os.startsWith("Windows") -> "windows-x86_64" to "mingw_x64"
        else -> "linux-x86_64" to "linux_x64"
    }

/** The clang and the mingw sysroot this K/N links Windows binaries with, as `mingwX64.profile` reads them. */
fun konanMingw(): Map<String, String> {
    // Forward slashes: the profile's conf values are Python literals, where a Windows `\U` is an escape.
    val data = (System.getenv("KONAN_DATA_DIR") ?: "${System.getProperty("user.home")}/.konan").replace('\\', '/')
    val (dir, host) = konanHost
    val props = Properties()
    file("$data/kotlin-native-prebuilt-$dir-$kotlinVersion/konan/konan.properties").reader().use(props::load)

    // Values point at other keys with a leading `$`, e.g. llvmHome.<host> → $llvm.<host>.user. The host's own LLVM
    // rather than its mingw targetToolchain: on Windows that one is the sysroot's gcc, and the profile drives clang.
    fun resolve(key: String): String = props.getProperty(key).trim().let { if (it.startsWith("$")) resolve(it.drop(1)) else it }
    return mapOf(
        "KONAN_DEPENDENCIES" to "$data/dependencies",
        "KONAN_LLVM" to resolve("llvmHome.$host"),
        "KONAN_MINGW" to resolve("targetSysRoot.mingw_x64"),
    )
}

// Conan's cache is not safe for concurrent installs: two `conan install` runs that fetch the same recipe at once fail
// with "Reference ... already exists". Gradle runs tasks in parallel (also within a project, with the configuration
// cache), so every conanInstall task of every module shares this service and they run one at a time.
abstract class ConanCache : BuildService<BuildServiceParameters.None>

/** How many conan installs may run at once across the build. */
val conanConcurrency = 1
val conanCache =
    gradle.sharedServices.registerIfAbsent("conanCache", ConanCache::class) {
        maxParallelUsages.set(conanConcurrency)
    }

// Conan wants a profile for the machine it runs on; nothing is built for it, so the host's own target profile does.
val buildProfile = if (os.startsWith("Windows")) "mingwX64.profile" else "macosArm64.profile"

for (target in targets) {
    tasks.register<Exec>("conanInstall${target.replaceFirstChar(Char::uppercase)}") {
        val out = layout.buildDirectory.dir("conan/$target")
        val profile = profiles.file("$target.profile")
        inputs.files(file("conanfile.txt"), file("conan.lock"), profile)
        outputs.dir(out)
        usesService(conanCache)
        if (target in built) environment(konanMingw())
        commandLine(
            "conan",
            "install",
            projectDir.path,
            "--lockfile=${file("conan.lock").path}",
            "-pr:h=${profile.asFile.path}",
            "-pr:b=${profiles.file(buildProfile).asFile.path}",
            if (target in built) "--build=missing" else "--build=never",
            "--deployer=direct_deploy",
            "--deployer-folder=${out.get().asFile.path}",
            "--output-folder=${out.get().asFile.path}/generators",
        )
    }
}
