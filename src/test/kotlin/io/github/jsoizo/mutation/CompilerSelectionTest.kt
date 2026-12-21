package io.github.jsoizo.mutation

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CompilerSelectionTest {
    @Test
    fun selectsPackagedCompilerByMinorVersion() {
        assertEquals("compiler-2.3.jar", compilerResource("2.3.21"))
        assertEquals("compiler-2.4.jar", compilerResource("2.4.10"))
        assertEquals("compiler-2.4.jar", compilerResource("2.4.21"))
        assertEquals("compiler-2.5.jar", compilerResource("2.5.0"))
    }

    @Test
    fun rejectsUnknownAndPrereleaseCompilers() {
        for (version in listOf("2.2.21", "3.0.0", "2.5.0-RC", "2.3")) {
            assertThrows(GradleException::class.java) { compilerResource(version) }
        }
    }
}
