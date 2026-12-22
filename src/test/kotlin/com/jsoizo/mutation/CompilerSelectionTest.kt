package com.jsoizo.mutation

import org.gradle.api.GradleException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
            assertFailsWith<GradleException> { compilerResource(version) }
        }
    }
}
