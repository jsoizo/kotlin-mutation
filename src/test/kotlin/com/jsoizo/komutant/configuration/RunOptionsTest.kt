package com.jsoizo.komutant.configuration

import com.jsoizo.komutant.MutationPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.gradle.api.GradleException

class RunOptionsTest {
    private val desktop = MutationTarget.Jvm("desktop", "desktopTest")
    private val host = MutationTarget.Native("host", NativePlatform.MACOS_ARM64, "hostTest")

    @Test
    fun readsTheOptionsAndFallsBackToTheBuildScript() {
        assertEquals(
            RunOptions(
                listOf(host),
                skippedPlatforms = emptySet(),
                RunPolicy(baselineTimeoutSeconds = 1200, fixedMutantTimeoutSeconds = 60, failFast = false),
                failOnSurvivors = true,
                diffBase = "origin/main",
                diffScope = DiffScope.FILE,
                selectRelevantTests = true,
            ),
            options(
                "komutant.targets" to " host ",
                "komutant.baselineTimeoutSeconds" to "1200",
                "komutant.timeoutSeconds" to "60",
                "komutant.failFast" to "false",
                "komutant.diffBase" to "origin/main",
                "komutant.diffScope" to "file",
                "komutant.failOnSurvivors" to "true",
                "komutant.selectRelevantTests" to "true",
            ),
        )
        assertEquals(
            RunOptions(
                listOf(desktop, host),
                skippedPlatforms = emptySet(),
                RunPolicy(baselineTimeoutSeconds = 300, fixedMutantTimeoutSeconds = null, failFast = true),
                failOnSurvivors = false,
                diffBase = null,
                diffScope = DiffScope.LINE,
                selectRelevantTests = false,
            ),
            options("sample" to "1"),
        )
    }

    @Test
    fun selectsCustomNamedTargetsByPlatform() {
        assertEquals(listOf(desktop), options(platforms = { setOf(MutationPlatform.JVM) }).targets)
        assertEquals(listOf(host), options(platforms = { setOf(MutationPlatform.MACOS_ARM64) }).targets)

        val both = setOf(MutationPlatform.MACOS_ARM64, MutationPlatform.JVM)
        assertEquals(listOf(desktop, host), options(platforms = { both }).targets)
        val partial = options(platforms = { both }, available = listOf(desktop))
        assertEquals(listOf(desktop), partial.targets)
        assertEquals(setOf(MutationPlatform.MACOS_ARM64), partial.skippedPlatforms)
    }

    @Test
    fun targetNamesSkipThePlatformProviderForEitherPropertySource() {
        val property = "komutant.targets" to "host"
        val missingPlatforms = { error("No platform value") }

        for (commandLineNames in listOf(setOf(property.first), emptySet())) {
            val result = options(property, platforms = missingPlatforms, commandLineNames = commandLineNames)
            assertEquals(listOf(host), result.targets)
            assertEquals(emptySet(), result.skippedPlatforms)
        }
    }

    @Test
    fun explainsWhenNoRunnableTargetsMatchThePlatforms() {
        val mac = setOf(MutationPlatform.MACOS_ARM64)
        for ((available, description) in
            listOf(listOf(desktop) to "[desktop (JVM)]", emptyList<MutationTarget>() to "[]")) {
            val error = assertFailsWith<GradleException> { options(platforms = { mac }, available = available) }
            assertEquals(
                "No runnable mutation targets match komutant.platforms [MACOS_ARM64]. Available targets: $description.",
                error.message,
            )
        }
    }

    @Test
    fun explainsWhyTheRequestedAndroidTargetIsMissing() {
        val hint = "Add host tests."
        val attempts =
            listOf(
                { options(available = emptyList(), missingAndroidHint = hint) },
                { options("komutant.targets" to "android", missingAndroidHint = hint) },
                { options(platforms = { setOf(MutationPlatform.ANDROID) }, missingAndroidHint = hint) },
            )
        for (attempt in attempts) {
            val message = assertFailsWith<GradleException> { attempt() }.message.orEmpty()
            assertTrue(message.endsWith(". $hint"), message)
        }
        val typo =
            assertFailsWith<GradleException> { options("komutant.targets" to "desktpo", missingAndroidHint = hint) }
        assertFalse(hint in typo.message.orEmpty(), typo.message)
    }

    @Test
    fun explainsInvalidOptions() {
        val cases =
            listOf(
                ("komutant.targets" to "js") to
                    "Invalid value for -Pkomutant.targets: js. Available targets: [desktop, host].",
                ("komutant.timeoutSeconds" to "abc") to
                    "Invalid value for -Pkomutant.timeoutSeconds: abc. Use a positive number of seconds.",
                ("komutant.timeoutSeconds" to "0") to
                    "Invalid value for -Pkomutant.timeoutSeconds: 0. Use a positive number of seconds.",
                ("komutant.baselineTimeoutSeconds" to "0") to
                    "Invalid value for -Pkomutant.baselineTimeoutSeconds: 0. Use a positive number of seconds.",
                ("komutant.baselineTimeoutSeconds" to "-1") to
                    "Invalid value for -Pkomutant.baselineTimeoutSeconds: -1. Use a positive number of seconds.",
                ("komutant.failFast" to "yes") to "Invalid value for -Pkomutant.failFast: yes. Use true or false.",
                ("komutant.failOnSurvivors" to "yes") to
                    "Invalid value for -Pkomutant.failOnSurvivors: yes. Use true or false.",
                ("komutant.selectRelevantTests" to "yes") to
                    "Invalid value for -Pkomutant.selectRelevantTests: yes. Use true or false.",
                ("komutant.diffScope" to "lines") to "Invalid value for -Pkomutant.diffScope: lines. Use line or file.",
                ("komutant.target" to "desktop") to
                    "Unknown options: [komutant.target]. " +
                        "Available options: [komutant.targets, komutant.baselineTimeoutSeconds, komutant.timeoutSeconds, komutant.failFast, " +
                        "komutant.failOnSurvivors, komutant.diffBase, komutant.diffScope, komutant.selectRelevantTests]",
            )
        for ((option, message) in cases) {
            assertEquals(message, assertFailsWith<GradleException> { options(option) }.message)
        }
    }

    private fun options(
        vararg properties: Pair<String, String>,
        platforms: () -> Set<MutationPlatform> = { emptySet() },
        available: List<MutationTarget> = listOf(desktop, host),
        missingAndroidHint: String? = null,
        commandLineNames: Set<String> = properties.map { it.first }.toSet(),
    ): RunOptions =
        runOptions(
            HostTargets(available, missingAndroidHint),
            BuildScriptOptions(
                platforms,
                baselineTimeoutSeconds = 300,
                failFast = true,
                failOnSurvivors = false,
                selectRelevantTests = false,
            ),
            GradleProperties(commandLineNames, mapOf(*properties)::get),
        )
}
