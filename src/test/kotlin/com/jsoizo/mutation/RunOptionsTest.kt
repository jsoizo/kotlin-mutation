package com.jsoizo.mutation

import org.gradle.api.GradleException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RunOptionsTest {
    private val desktop = MutationTarget("desktop", MutationRuntime.JVM)
    private val host = MutationTarget("host", MutationRuntime.MACOS_ARM64)

    @Test
    fun readsTheOptionsAndFallsBackToTheBuildScript() {
        assertEquals(
            RunOptions(listOf(host), timeoutSeconds = 60, failFast = false),
            options("mutation.targets" to " host ", "mutation.timeoutSeconds" to "60", "mutation.failFast" to "false"),
        )
        assertEquals(RunOptions(listOf(desktop, host), timeoutSeconds = null, failFast = true), options("sample" to "1"))
    }

    @Test
    fun explainsInvalidOptions() {
        val cases = listOf(
            ("mutation.targets" to "js") to "Invalid value for -Pmutation.targets: js. Available targets: [desktop, host]",
            ("mutation.timeoutSeconds" to "abc") to
                "Invalid value for -Pmutation.timeoutSeconds: abc. Use a positive number of seconds.",
            ("mutation.timeoutSeconds" to "0") to "Invalid value for -Pmutation.timeoutSeconds: 0. Use a positive number of seconds.",
            ("mutation.failFast" to "yes") to "Invalid value for -Pmutation.failFast: yes. Use true or false.",
            ("mutation.target" to "desktop") to "Unknown options: [mutation.target]. " +
                "Available options: [mutation.targets, mutation.timeoutSeconds, mutation.failFast]",
        )
        for ((option, message) in cases) {
            assertEquals(message, assertFailsWith<GradleException> { options(option) }.message)
        }
    }

    private fun options(vararg properties: Pair<String, String>): RunOptions =
        mapOf(*properties).let { runOptions(listOf(desktop, host), it.keys, failFastByDefault = true, it::get) }
}
