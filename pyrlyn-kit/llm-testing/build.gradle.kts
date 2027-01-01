// Test doubles for programs that talk to a model: a scripted provider, and a model server behind the http interface.
configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
    sourceSets.commonMain.dependencies {
        api(project(":llm-wire"))
        api(project(":http"))
    }
}
