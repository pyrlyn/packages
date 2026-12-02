package shared.settings

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DetektConventionPluginTest {
    @TempDir
    lateinit var projectDir: File

    @BeforeEach
    fun fixture() {
        write(
            "settings.gradle.kts",
            """
            rootProject.name = "fixture"
            include("lib")
            dependencyResolutionManagement { repositories { mavenCentral() } }
            """.trimIndent(),
        )
        write("gradle.properties", "org.gradle.configuration-cache=true\n")
        // Two modules, because they share one config file in the root build directory.
        for (module in listOf("", "lib/")) {
            write(
                "${module}build.gradle.kts",
                """
                plugins {
                    base
                    id("shared.settings.detekt")
                }
                """.trimIndent(),
            )
            // Longer than detekt's default MaxLineLength, which only the shared config turns off:
            // a passing build also proves the shared config reached detekt.
            write("${module}src/main/kotlin/Sample.kt", "const val SAMPLE = \"${"x".repeat(LONG_LINE)}\"\n")
        }
        File(System.getProperty("verificationMetadata"))
            .copyTo(projectDir.resolve("gradle/verification-metadata.xml"))
    }

    @Test
    fun `detekt finds the shared config after clean when the configuration cache is reused`() {
        gradle("build").build()
        gradle("clean").build()

        val result = gradle("build").build()

        assertTrue("Reusing configuration cache" in result.output, result.output)
        assertEquals(listOf(TaskOutcome.SUCCESS, TaskOutcome.SUCCESS), result.detekt())
    }

    @Test
    fun `detekt finds the shared config when clean and build run in one invocation`() {
        gradle("build").build()

        val result = gradle("clean", "build").build()

        assertEquals(listOf(TaskOutcome.SUCCESS, TaskOutcome.SUCCESS), result.detekt())
    }

    @Test
    fun `the root override is merged after the shared config`() {
        write("config/detekt/detekt.yml", "style:\n  MaxLineLength:\n    active: true\n")

        val result = gradle("build", "--continue").buildAndFail()

        assertEquals(listOf(TaskOutcome.FAILED, TaskOutcome.FAILED), result.detekt())
        assertTrue("MaxLineLength" in result.output, result.output)
    }

    private fun gradle(vararg arguments: String): GradleRunner =
        GradleRunner.create().withProjectDir(projectDir).withPluginClasspath().withArguments(*arguments)

    private fun BuildResult.detekt(): List<TaskOutcome?> = listOf(":detekt", ":lib:detekt").map { task(it)?.outcome }

    private fun write(path: String, text: String) {
        projectDir.resolve(path).apply { parentFile.mkdirs() }.writeText(text)
    }

    private companion object {
        const val LONG_LINE = 200
    }
}
