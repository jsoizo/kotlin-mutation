package com.jsoizo.mutation

import java.io.File

internal class MutationFiles(work: File, target: String) {
    val manifest = work.resolve("mutation/$target.json")
    val testResults = work.resolve("test-results/${target}Test")
    val testRunFailure = work.resolve("mutation/$target-test-run-failed")
}
