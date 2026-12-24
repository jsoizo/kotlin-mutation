import groovy.json.JsonSlurper
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import org.gradle.process.ExecOperations

abstract class CheckGradleIntegration : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations
}

fun withSentinel(fixture: File, work: File, verify: (Process) -> Unit) {
    work.mkdirs()
    val dir = Files.createTempDirectory(work.toPath(), "sentinel-").toFile()
    try {
        val javaHome = File(System.getProperty("java.home"))
        val java = javaHome.resolve("bin/java").copyTo(dir.resolve("jdk/bin/java"))
        java.setExecutable(true)
        Files.createSymbolicLink(dir.resolve("jdk/lib").toPath(), javaHome.resolve("lib").toPath())

        val ready = dir.resolve("started")
        val log = dir.resolve("sentinel.log")
        val process = ProcessBuilder(java.path, fixture.resolve("Sentinel.java").path, ready.path)
            .redirectErrorStream(true)
            .redirectOutput(log)
            .start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (!ready.exists() && process.isAlive && System.nanoTime() < deadline) Thread.sleep(50)
            check(ready.isFile && process.isAlive) { "Sentinel failed to start. ${log.readText()}" }
            verify(process)
        } finally {
            process.destroyForcibly().waitFor()
        }
    } finally {
        Files.walk(dir.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }
}

tasks.register<CheckGradleIntegration>("checkGradleIntegration") {
    group = "verification"
    description = "Run the published mutation plugin in a multi-project KMP fixture."
    dependsOn("publishAllPublicationsToSampleRepository")

    val fixture = file("integration-test")
    val executable = requireNotNull(gradle.gradleHomeDir).resolve("bin/gradle")
    val offline = gradle.startParameter.isOffline
    val kotlinVersion = providers.gradleProperty("sample.kotlinVersion")
    val probe = providers.gradleProperty("integration.probe")

    doLast {
        val verdicts = listOf("KILLED", "SURVIVED", "NO_COVERAGE")
        val probes = mapOf(
            "cross-target" to verdicts,
        )
        val requested = probe.orNull
        require(requested == null || requested in probes) { "Set integration.probe to one of ${probes.keys}." }
        if (requested == "cross-target") {
            require(System.getProperty("os.name") == "Mac OS X" && System.getProperty("os.arch") == "aarch64") {
                "The cross-target probe requires Apple Silicon and the Kotlin/Native toolchain."
            }
        }

        val scenarios = if (requested == null) {
            mapOf(
                "verdicts" to verdicts,
                "junit4" to verdicts,
                "failing-finalizer" to listOf("ERROR", "ERROR", "ERROR"),
                "reset-environment" to verdicts,
                "failing-baseline" to listOf("ERROR", "ERROR", "ERROR"),
                "test-process-crash" to verdicts,
                "post-test-failure" to listOf("ERROR", "ERROR", "NO_COVERAGE"),
                "workers" to verdicts,
                "timeout" to listOf("TIMEOUT", "SURVIVED", "NO_COVERAGE"),
                "endless-output" to listOf("TIMEOUT", "SURVIVED", "NO_COVERAGE"),
                "daemon-crash" to listOf("ERROR", "SURVIVED", "NO_COVERAGE"),
                "worker-settings" to verdicts,
            )
        } else {
            mapOf(requested to probes.getValue(requested))
        }
        val output = fixture.resolve("shared/build/mutation")
        val reportFile = output.resolve("report.json")

        fun verifyScenario(scenario: String, expectedStatuses: List<String>) {
            Files.deleteIfExists(reportFile.toPath())
            val postTestRun = if (scenario == "post-test-failure") {
                Files.deleteIfExists(output.resolve("post-test-baseline").toPath())
                UUID.randomUUID().toString()
            } else {
                null
            }
            val log = fixture.resolve("build/$scenario.log")
            log.parentFile.mkdirs()
            fun requireOutcome(condition: Boolean, mismatch: () -> String) {
                check(condition) {
                    mismatch() + "\n" + log.readLines().takeLast(30).joinToString("\n")
                }
            }

            val result = log.outputStream().use { childOutput ->
                execOperations.exec {
                    commandLine(
                        executable, "-p", fixture, ":shared:testMutant", "--console=plain",
                        "-Pmutation.targets=jvm", "-Pintegration.scenario=$scenario",
                        "-Pintegration.projectValue=project value", "-Dintegration.systemValue=system value",
                    )
                    if (offline) args("--offline")
                    if (scenario == "timeout") args("-Pmutation.timeoutSeconds=40")
                    if (scenario == "workers") args("-Pmutation.workers=2")
                    if (scenario == "worker-settings") args("--info", "-Dorg.gradle.daemon=false")
                    postTestRun?.let { args("-Pintegration.postTestRun=$it") }
                    kotlinVersion.orNull?.let { args("-Psample.kotlinVersion=$it") }
                    environment("MUTATION_FIXTURE_VALUE", "environment value")
                    standardOutput = childOutput
                    errorOutput = childOutput
                    isIgnoreExitValue = true
                }
            }
            requireOutcome(reportFile.isFile) { "$scenario did not produce a report." }
            val report = JsonSlurper().parse(reportFile) as Map<*, *>
            val targets = report["targets"] as Map<*, *>
            requireOutcome(report["schemaVersion"] == 1 && targets.keys == setOf("jvm")) {
                "Unexpected report schema or targets in $reportFile."
            }
            val jvm = targets["jvm"] as Map<*, *>
            val baseline = (jvm["baseline"] as Map<*, *>?).orEmpty()
            val mutants = (jvm["mutants"] as List<*>).map { it as Map<*, *> }
            val expectedBaseline = if (scenario in setOf("failing-baseline", "failing-finalizer")) "ERROR" else "PASSED"
            requireOutcome(baseline["status"] == expectedBaseline) {
                "$scenario expected baseline $expectedBaseline, got $baseline."
            }
            if (scenario == "failing-finalizer") {
                val logFile = output.resolve(baseline["log"] as String)
                requireOutcome(baseline["failedTests"] == null && "Fixture cleanup failed" in logFile.readText()) {
                    "Expected a Gradle cleanup failure after passing tests, got $baseline."
                }
            }
            val expressions = listOf("value < 10", "age < 12", "temperature < 15")
            val expected = expressions.zip(expectedStatuses).toMap()
            if (postTestRun != null) {
                val expectedActionFailures = expected.filterValues { it == "ERROR" }.keys
                val actionFailures = mutants.filter { it["original"] in expectedActionFailures }
                val logs = actionFailures.mapNotNull { (it["log"] as? String)?.let { path -> output.resolve(path) } }.toSet()
                val message = "Fixture post-test action failed ($postTestRun)"
                requireOutcome(
                    logs.size == expectedActionFailures.size &&
                        actionFailures.all { it["failedTests"] == null } &&
                        logs.all { it.isFile && it.useLines { lines -> lines.any { line -> message in line } } },
                ) {
                    "$scenario expected each covered mutant to reach the failing post-test action after passing its tests. Got $actionFailures."
                }
            }
            val actual = mutants.associate { it["original"] to it["status"] }
            requireOutcome(mutants.size == expected.size && actual == expected &&
                mutants.all { it["file"] == "src/commonMain/kotlin/Limits.kt" }) {
                "$scenario expected $expected in Limits.kt, got $actual. See $reportFile."
            }
            val failure = if (scenario == "failing-baseline") baseline else mutants.singleOrNull { it["status"] == "KILLED" }
            if (failure != null) {
                val failedTests = when (scenario) {
                    "test-process-crash" -> null
                    "junit4" -> listOf("integration.LimitsTest.checksBoundary[jvm]")
                    else -> listOf("integration.LimitsTest.checksBoundary()[jvm]")
                }
                requireOutcome(failure["failedTests"] == failedTests) { "$scenario expected $failedTests, got $failure." }
            }
            if (scenario == "workers") {
                val logs = output.resolve("jvm").list().orEmpty().toSet() - "build.log"
                val covered = mutants.filter { it["status"] != "NO_COVERAGE" }.map { "${it["id"]}.log" }
                val expectedLogs = setOf("0.log", "0-worker-1.log") + covered
                requireOutcome(logs == expectedLogs) { "$scenario expected the logs $expectedLogs, got $logs." }
                val recompiled = logs.filter { name ->
                    output.resolve("jvm/$name").readLines().any { it in setOf("> Task :shared:generateStamp", "> Task :shared:compileKotlinJvm") }
                }
                requireOutcome(recompiled.isEmpty()) { "$scenario compiled the shared code again in $recompiled." }
                val withoutService = logs.filter { "Started the service" !in output.resolve("jvm/$it").readText() }
                requireOutcome(withoutService.isEmpty()) { "$scenario did not start the service in $withoutService." }
            }
            val expectedLog = when (scenario) {
                "daemon-crash" -> listOf("Gradle build daemon disappeared unexpectedly")
                "worker-settings" -> listOf("Daemon will be stopped at the end of the build", "Task ':shared:jvmTest' is not up-to-date")
                else -> emptyList()
            }
            if (expectedLog.isNotEmpty()) {
                val workerLog = output.resolve(mutants.single { it["original"] == expressions.first() }["log"] as String).readText()
                requireOutcome(expectedLog.all { it in workerLog }) { "$scenario expected $expectedLog in the worker log, got:\n$workerLog" }
            }
            val expectedExit = if ("ERROR" in expectedStatuses) 1 else 0
            requireOutcome(result.exitValue == expectedExit) {
                "$scenario expected Gradle exit $expectedExit, got ${result.exitValue}."
            }
        }

        for ((scenario, expectedStatuses) in scenarios) {
            if (scenario == "timeout") {
                withSentinel(fixture, output.resolve("work")) { process ->
                    verifyScenario(scenario, expectedStatuses)
                    check(process.isAlive) { "Mutation timeout terminated the unrelated sentinel process." }
                }
            } else {
                verifyScenario(scenario, expectedStatuses)
            }
            logger.lifecycle("Passed Gradle integration case $scenario.")
        }
    }
}
