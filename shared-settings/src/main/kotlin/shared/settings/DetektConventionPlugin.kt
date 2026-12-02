package shared.settings

import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.work.DisableCachingByDefault

/**
 * detekt (dev.detekt) for one Kotlin module.
 * Config: detekt defaults + shared shared-settings detekt.yml + optional `<root>/config/detekt/detekt.yml` override.
 * Baseline: `<module>/detekt-baseline.xml` (create/refresh with `detektBaseline`; missing file = no baseline).
 * Task `detekt` (source-only analysis, works for KMP/Kotlin Native) is wired into `check`, and every
 * test task depends on it, so it runs before tests. No detekt-formatting: formatting stays with ktlint.
 */
class DetektConventionPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply("dev.detekt")
        val shared = sharedConfig(project.rootProject)
        val override = project.rootProject.file("config/detekt/detekt.yml")
        project.extensions.configure(DetektExtension::class.java) {
            buildUponDefaultConfig.set(true)
            parallel.set(true)
            // KMP: the plain `detekt`/`detektBaseline` tasks default to src/main/kotlin; point them at every source set.
            source.setFrom(project.fileTree("src") { include("*/kotlin/**/*.kt", "*/kotlin/**/*.kts") })
            // The task, not its path: every task reading `config` then depends on the one that writes the file.
            config.setFrom(listOfNotNull(shared, override.takeIf { it.exists() }))
            baseline.set(project.file("detekt-baseline.xml"))
        }
        project.tasks.withType(Detekt::class.java).configureEach {
            exclude("**/build/**", "**/generated/**")
        }
        project.tasks.named("check") { dependsOn("detekt") }
        project.tasks.withType(AbstractTestTask::class.java).configureEach { dependsOn("detekt") }
    }

    /**
     * The task writing `<root>/build/shared-settings/detekt.yml`, registered once in the root project because every
     * module shares the file. A task, not a write in [apply]: a reused configuration cache skips [apply], so only
     * a task brings the file back after `clean`.
     */
    private fun sharedConfig(root: Project): TaskProvider<out Task> =
        if (SHARED_TASK in root.tasks.names) {
            // Untyped: modules may load this plugin in different classloaders, where the task class differs.
            root.tasks.named(SHARED_TASK)
        } else {
            root.tasks.register(SHARED_TASK, WriteSharedDetektConfig::class.java) {
                content.set(SHARED)
                output.set(root.layout.buildDirectory.file("shared-settings/detekt.yml"))
            }
        }

    private companion object {
        const val SHARED_TASK = "sharedDetektConfig"
        val SHARED: String = DetektConventionPlugin::class.java
            .getResourceAsStream("/shared/settings/detekt.yml")!!.bufferedReader().readText()
    }
}

@DisableCachingByDefault(because = "Writing the file is cheaper than a build cache round trip")
abstract class WriteSharedDetektConfig : DefaultTask() {
    @get:Input
    abstract val content: Property<String>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun write() {
        output.get().asFile.writeText(content.get())
    }
}
