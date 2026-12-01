// Reusable glass components for Compose Multiplatform. ktlint and detekt come from shared-settings, as in the consumers.
plugins {
    kotlin("multiplatform") version "2.4.21" apply false
    kotlin("plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.compose") version "1.12.2" apply false
    // Android target of the Kotlin Multiplatform modules (Android Gradle Plugin).
    id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
    id("shared.settings.ktlint") apply false
    id("shared.settings.detekt") apply false
}

// SDK levels of the Android target, from gradle.properties.
val androidCompileSdk = providers.gradleProperty("pyrlyn.android.compileSdk").get().toInt()
val androidMinSdk = providers.gradleProperty("pyrlyn.android.minSdk").get().toInt()

// Consumers include this build and name `pyrlyn.glass:<module>`; Gradle substitutes the projects, nothing is published.
subprojects {
    group = "pyrlyn.glass"
    pluginManager.apply("org.jetbrains.kotlin.multiplatform")
    pluginManager.apply("com.android.kotlin.multiplatform.library")
    pluginManager.apply("shared.settings.ktlint")
    pluginManager.apply("shared.settings.detekt")
    configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
        jvmToolchain(21)
        jvm()
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
        wasmJs { browser { testTask { enabled = false } } }
        // Mobile targets compile only; the UI tests stay on jvm.
        iosArm64()
        iosSimulatorArm64()
        extensions.configure<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>("android") {
            namespace = "pyrlyn.glass.${project.name}"
            compileSdk = androidCompileSdk
            minSdk = androidMinSdk
        }
        compilerOptions { allWarningsAsErrors.set(true) }
        sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
    }
}
