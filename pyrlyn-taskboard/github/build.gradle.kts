// The GitHub tracker of :sync: a board's tasks as issues, over the REST API. Platform-free; the host gives it an
// HTTP client and a token.
configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
    sourceSets {
        commonMain.dependencies {
            api(project(":sync"))
            api("pyrlyn.kit:http")
        }
        commonTest.dependencies { implementation(project(":testing")) }
    }
}
