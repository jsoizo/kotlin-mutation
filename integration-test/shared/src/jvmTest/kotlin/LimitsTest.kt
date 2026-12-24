package integration

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// JUnit 4 reports a class without tests as a failure if Gradle takes it for a test class
class NotATest

class LimitsTest {
    @Test
    fun checksBoundary() {
        val scenario = System.getProperty("integration.scenario")
        val value = when (scenario) {
            "failing-baseline" -> 9
            "post-test-failure" -> 11
            else -> 10
        }
        val fitsLimit = fits(value)
        if (scenario == "timeout" && fitsLimit) Thread.sleep(60_000)
        if (scenario == "test-process-crash" && fitsLimit) Runtime.getRuntime().halt(1)
        assertFalse(fitsLimit)
    }

    @Test
    fun coversChildAge() {
        assertTrue(isChild(7))
        System.getProperty("integration.server")?.let { assertTrue(File(it).exists()) }
    }

    @Test
    fun seesBuildConfiguration() {
        assertEquals("project value", System.getProperty("integration.projectValue"))
        assertEquals("system value", System.getProperty("integration.systemValue"))
        assertEquals("environment value", System.getenv("MUTATION_FIXTURE_VALUE"))
    }
}
