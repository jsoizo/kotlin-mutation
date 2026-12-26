package com.jsoizo.mutation

import org.gradle.api.GradleException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CompilerSelectionTest {
    @Test
    fun selectsPublishedCompilerByMinorVersion() {
        assertEquals("com.jsoizo:kotlin-mutation-compiler-2.3", compilerCoordinates("2.3.21").substringBeforeLast(':'))
        assertEquals("com.jsoizo:kotlin-mutation-compiler-2.4", compilerCoordinates("2.4.10").substringBeforeLast(':'))
        assertEquals("com.jsoizo:kotlin-mutation-compiler-2.4", compilerCoordinates("2.4.21").substringBeforeLast(':'))
        assertEquals("com.jsoizo:kotlin-mutation-compiler-2.5", compilerCoordinates("2.5.0").substringBeforeLast(':'))
    }

    @Test
    fun rejectsUnknownAndPrereleaseCompilers() {
        for (version in listOf("2.2.21", "3.0.0", "2.5.0-RC", "2.3")) {
            assertFailsWith<GradleException> { compilerCoordinates(version) }
        }
    }
}
