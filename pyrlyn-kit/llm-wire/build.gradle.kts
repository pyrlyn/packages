// What a program says to a language model and hears back, whatever vendor answers. No HTTP here: a wire
// (`:llm-openai`) translates it. The stream is a Flow and tool input is a JSON tree, so both are part of the API.
configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
    sourceSets.commonMain.dependencies {
        api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
    }
}
