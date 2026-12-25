package com.jsoizo.mutation

import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty

/** The `mutation` block of a build script. */
interface MutationExtension {
    /**
     * Tests that `testMutant` does not run, for example because they are slow. Other test tasks still run them.
     * Uses the patterns of Gradle's test filter, such as `com.example.SlowTest` or `*.SlowTest.readsLargeFile`.
     * Kotlin/Native does not match a class name without its package or `*.`.
     */
    val excludedTests: SetProperty<String>

    /**
     * Stops the run for a mutant at the first failed test. The report then lists only the tests that failed until the stop.
     * The baseline always runs every test. Off by default. `-Pmutation.failFast` overrides this value.
     */
    val failFast: Property<Boolean>
}
