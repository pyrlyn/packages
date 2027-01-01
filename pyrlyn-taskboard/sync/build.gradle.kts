// Two-way sync of a board with one tracker: the Remote interface a tracker implements, the merge and the sync run.
// Platform-free; a tracker module does the HTTP and the host keeps the state file.
configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
    sourceSets {
        commonMain.dependencies { api(project(":core")) }
        commonTest.dependencies { implementation(project(":testing")) }
    }
}
