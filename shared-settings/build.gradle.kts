plugins { `kotlin-dsl` }

val consumerPlugins = configurations.create("consumerPlugins")

dependencies {
    // compileOnly: the consumer's own Kotlin plugin (same version) is used at runtime.
    compileOnly(libs.kotlin.gradle.plugin)
    implementation(libs.ktlint.gradle.plugin)
    implementation(libs.detekt.gradle.plugin)
    // compileOnly: the consumer declares these plugins (with versions) itself; only their API types are compiled against.
    compileOnly(libs.kover.gradle.plugin)
    // gradleTestKit() is added to the test source set by java-gradle-plugin (part of kotlin-dsl).
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    consumerPlugins(libs.kotlin.gradle.plugin)
}

// The detekt plugin loads Kotlin Gradle plugin classes, which the consumer brings. The TestKit builds have no
// consumer, so the plugin joins the classpath injected into them.
tasks.pluginUnderTestMetadata { pluginClasspath.from(consumerPlugins) }

tasks.test {
    useJUnitPlatform()
    // Gradle reads verification metadata only in a root build, so the TestKit builds get a copy of this file
    // and what they download (detekt-cli) is checked against the same checksums.
    val verificationMetadata = layout.projectDirectory.file("gradle/verification-metadata.xml")
    inputs.file(verificationMetadata).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("verificationMetadata", verificationMetadata.asFile.path)
}

// The ktlint engine version reaches the plugin code as a generated constant.
val ktlintVersion = libs.versions.ktlintEngine.get()
val kotestVersion = libs.versions.kotest.get()
val jsonVersion = libs.versions.serializationJson.get()
val genDir = layout.buildDirectory.dir("generated/versions")
val genVersions = tasks.register("genVersions") {
    inputs.property("ktlint", ktlintVersion)
    inputs.property("kotest", kotestVersion)
    inputs.property("json", jsonVersion)
    outputs.dir(genDir)
    doLast {
        val f = genDir.get().file("shared/settings/Versions.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package shared.settings\n\ninternal object Versions {\n    const val KTLINT = \"$ktlintVersion\"\n    const val KOTEST = \"$kotestVersion\"\n    const val SERIALIZATION_JSON = \"$jsonVersion\"\n}\n")
    }
}
kotlin.sourceSets.main { kotlin.srcDir(genVersions) }
dependencies {
}

gradlePlugin {
    plugins {
        register("native") {
            id = "shared.settings.native"
            implementationClass = "shared.settings.NativeConventionPlugin"
            description = "Kotlin/Native dev and release build settings for every subproject using Kotlin Multiplatform"
        }
        register("detekt") {
            id = "shared.settings.detekt"
            implementationClass = "shared.settings.DetektConventionPlugin"
            description = "detekt static analysis with the shared config; detekt runs before every test task"
        }
        register("kmp") {
            id = "shared.settings.kmp"
            implementationClass = "shared.settings.KmpConventionPlugin"
            description = "Root plugin: KMP + serialization + Dokka + KSP/Kotest for every subproject, aggregated Dokka, opt-in Kover coverage"
        }
        register("cstatic") {
            id = "shared.settings.cstatic"
            implementationClass = "shared.settings.CStaticConventionPlugin"
            description = "Compile a module's own C helpers into a static library linked via cinterop staticLibraries"
        }
        register("ktlint") {
            id = "shared.settings.ktlint"
            implementationClass = "shared.settings.KtlintConventionPlugin"
            description = "ktlint check/format for a Kotlin module; ktlintCheck runs before every test task"
        }
        // The pre-rename ids, for branches made before the move that still reach this build through the
        // apps/ci-diffuser symlink. Remove them with the symlink once every consumer uses shared.settings.*.
        for (name in listOf("native", "detekt", "kmp", "cstatic", "ktlint")) {
            register("legacy-$name") {
                id = "ci.diffuser.$name"
                implementationClass = getByName(name).implementationClass
            }
        }
    }
}
