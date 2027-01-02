// The Chat Completions wire over the http interface; the consumer brings the client (`:http-ktor`).
configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
    sourceSets.commonMain.dependencies {
        api(project(":llm-wire"))
        api(project(":http"))
    }
    sourceSets.commonTest.dependencies { implementation(project(":llm-testing")) }
}
