import com.jsoizo.komutant.checks.BaselineStatus
import com.jsoizo.komutant.checks.Diff
import com.jsoizo.komutant.checks.MutantStatus
import com.jsoizo.komutant.checks.MutantStatus.ERROR
import com.jsoizo.komutant.checks.MutantStatus.KILLED
import com.jsoizo.komutant.checks.MutantStatus.NO_COVERAGE
import com.jsoizo.komutant.checks.MutantStatus.SURVIVED
import com.jsoizo.komutant.checks.MutantStatus.TIMEOUT
import com.jsoizo.komutant.checks.readPlan
import com.jsoizo.komutant.checks.readReport
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import javax.inject.Inject
import org.gradle.api.file.FileSystemOperations
import org.gradle.process.ExecOperations

buildscript {
    repositories { mavenCentral() }
    dependencies {
        classpath("com.jsoizo.build:build-logic")
    }
}

abstract class CheckGradleIntegration : DefaultTask() {
    @get:Inject abstract val execOperations: ExecOperations

    @get:Inject abstract val fileOperations: FileSystemOperations
}

fun mutatedFiles(buildOutput: File): List<File> {
    fun File.isMutated(): Boolean = "com/jsoizo/komutant/runtime" in readText(Charsets.ISO_8859_1)
    fun File.hasMutatedEntry(): Boolean =
        ZipFile(this).use { archive ->
            archive.entries().asSequence().any { entry ->
                "com/jsoizo/komutant/runtime" in archive.getInputStream(entry).readBytes().toString(Charsets.ISO_8859_1)
            }
        }
    return buildOutput
        .walk()
        .onEnter { it != buildOutput.resolve("komutant") }
        .filter { it.isFile && if (it.extension == "jar") it.hasMutatedEntry() else it.isMutated() }
        .toList()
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
        val process =
            ProcessBuilder(java.path, fixture.resolve("Sentinel.java").path, ready.path)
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
    description = "Run the published mutation plugin in a multi-project fixture with KMP and Kotlin/JVM modules."
    dependsOn("publishLocalPlugins")

    val fixture = file("integration-test")
    val repositories = listOf("repo", "compiler-repo").map { layout.buildDirectory.dir(it).get().asFile }
    val versionCatalogs = file("gradle")
    val diffFixture = layout.buildDirectory.dir("diff-fixture").get().asFile
    val executable = requireNotNull(gradle.gradleHomeDir).resolve("bin/gradle")
    val offline = gradle.startParameter.isOffline
    val kotlinVersion = providers.gradleProperty("sample.kotlinVersion")
    val probe = providers.gradleProperty("integration.probe")

    doLast {
        val standardStatuses = listOf(KILLED, SURVIVED, NO_COVERAGE)
        val probes =
            mapOf(
                "cross-target" to standardStatuses,
            )
        val requested = probe.orNull
        require(requested == null || requested == "test-tasks" || requested in probes) {
            "Set integration.probe to one of ${probes.keys + "test-tasks"}."
        }
        if (requested == "cross-target") {
            require(System.getProperty("os.name") == "Mac OS X" && System.getProperty("os.arch") == "aarch64") {
                "The cross-target probe requires Apple Silicon and the Kotlin/Native toolchain."
            }
        }

        val scenarios =
            if (requested == null) {
                mapOf(
                    "statuses" to standardStatuses,
                    // This scenario has duplicate originals and is checked separately below; only its statuses feed the
                    // exit-code checks.
                    "boolean-return" to listOf(KILLED, SURVIVED, NO_COVERAGE),
                    "fail-on-survivors-enabled" to standardStatuses,
                    "fail-on-survivors-overridden" to standardStatuses,
                    "junit4" to standardStatuses,
                    "failing-finalizer" to listOf(ERROR, ERROR, ERROR),
                    "reset-environment" to standardStatuses,
                    "failing-baseline" to listOf(ERROR, ERROR, ERROR),
                    "test-process-crash" to standardStatuses,
                    "post-test-failure" to listOf(ERROR, ERROR, NO_COVERAGE),
                    "kover" to standardStatuses,
                    "serialization" to standardStatuses + listOf(KILLED, KILLED),
                    "selected-tests-and-operators" to listOf(NO_COVERAGE, SURVIVED, NO_COVERAGE, KILLED),
                    "select-relevant-tests" to standardStatuses,
                    "excluded-operators" to emptyList(),
                    "file-patterns" to standardStatuses,
                    "fail-fast" to standardStatuses,
                    "fail-fast-overridden" to standardStatuses,
                    "timeout" to listOf(TIMEOUT, KILLED, NO_COVERAGE),
                    "endless-output" to listOf(TIMEOUT, SURVIVED, NO_COVERAGE),
                    "daemon-crash" to listOf(ERROR, SURVIVED, NO_COVERAGE),
                    "worker-settings" to standardStatuses,
                )
            } else if (requested == "test-tasks") {
                emptyMap()
            } else {
                mapOf(requested to probes.getValue(requested))
            }
        val output = fixture.resolve("shared/build/komutant")
        val reportFile = output.resolve("report.json")
        val htmlReport = output.resolve("report.html")

        fun runFixture(
            task: String,
            log: File,
            options: List<String>,
            project: File = fixture,
            extraEnvironment: Map<String, String> = emptyMap(),
        ): Int =
            log.outputStream().use { childOutput ->
                execOperations
                    .exec {
                        commandLine(
                            executable,
                            "-p",
                            project,
                            task,
                            "--console=plain",
                            "-Pintegration.projectValue=project value",
                            "-Dintegration.systemValue=system value",
                        )
                        args(options)
                        if (offline) args("--offline")
                        kotlinVersion.orNull?.let { args("-Psample.kotlinVersion=$it") }
                        environment("MUTATION_FIXTURE_VALUE", "environment value")
                        environment(extraEnvironment)
                        standardOutput = childOutput
                        errorOutput = childOutput
                        isIgnoreExitValue = true
                    }
                    .exitValue
            }

        fun verifyScenario(scenario: String, expectedStatuses: List<MutantStatus>) {
            Files.deleteIfExists(reportFile.toPath())
            Files.deleteIfExists(htmlReport.toPath())
            val postTestRun =
                if (scenario == "post-test-failure") {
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

            val targetOption =
                if (scenario in setOf("statuses", "cross-target")) emptyList() else listOf("-Pkomutant.targets=jvm")
            val options =
                targetOption +
                    "-Pintegration.scenario=$scenario" +
                    when (scenario) {
                        "timeout" -> listOf("-Pkomutant.timeoutSeconds=40")
                        "fail-fast-overridden" -> listOf("-Pkomutant.failFast=false")
                        "fail-on-survivors-overridden" -> listOf("-Pkomutant.failOnSurvivors=false")
                        "worker-settings" ->
                            listOf(
                                "--configuration-cache",
                                "--info",
                                "-Dorg.gradle.daemon=false",
                                "-x",
                                "shared:jvmTest",
                                // Like gradle.properties, this sets a project property without -P
                                "-Dorg.gradle.project.komutant.invocationDir=missing",
                            )
                        else -> emptyList()
                    } +
                    listOfNotNull(postTestRun?.let { "-Pintegration.postTestRun=$it" })
            val exitCode = runFixture(":shared:testMutant", log, options)
            requireOutcome(reportFile.isFile && htmlReport.isFile) { "$scenario did not produce both reports." }
            val report = readReport(reportFile)
            requireOutcome(report.schemaVersion == 1 && report.complete && report.targets.keys == setOf("jvm")) {
                "Unexpected report schema or targets in $reportFile."
            }
            val excludedTests =
                if (scenario == "selected-tests-and-operators") listOf("integration.LimitsTest.checksBoundary")
                else null
            requireOutcome(report.excludedTests == excludedTests) {
                "$scenario expected the excluded tests $excludedTests, got ${report.excludedTests}."
            }
            val filePatterns = listOf(report.includedFiles, report.excludedFiles)
            val expectedPatterns =
                if (scenario == "file-patterns")
                    listOf(listOf("**/kotlin/**", "**/missing/**"), listOf("**/serialization/**"))
                else listOf(null, null)
            requireOutcome(filePatterns == expectedPatterns) {
                "$scenario expected the file patterns $expectedPatterns, got $filePatterns."
            }
            val includedOperators =
                when (scenario) {
                    "selected-tests-and-operators" -> listOf("boundary")
                    "boolean-return" -> listOf("boolean-return")
                    else -> null
                }
            requireOutcome(report.includedOperators == includedOperators) {
                "$scenario expected the included mutation operators $includedOperators, got ${report.includedOperators}."
            }
            val jvm = report.targets.getValue("jvm")
            val baseline = jvm.baseline
            val mutants = jvm.mutants
            val expectedBaseline =
                if (scenario in setOf("failing-baseline", "failing-finalizer")) BaselineStatus.ERROR
                else BaselineStatus.PASSED
            requireOutcome(baseline?.status == expectedBaseline) {
                "$scenario expected baseline $expectedBaseline, got $baseline."
            }
            if (scenario == "failing-finalizer") {
                requireOutcome(
                    baseline != null &&
                        baseline.failedTests == null &&
                        "Fixture cleanup failed" in output.resolve(baseline.log).readText(),
                ) {
                    "Expected a Gradle cleanup failure after passing tests, got $baseline."
                }
            }
            val limits = "src/commonMain/kotlin/Limits.kt"
            val order = "src/serialization/kotlin/Order.kt"
            val expressions =
                listOf(
                    "value < 10" to limits,
                    "age < 12" to limits,
                    "temperature < 15" to limits,
                    "quantity > 0" to order,
                    "require(quantity > 0)" to order,
                )
            val expected = if (scenario == "boolean-return") emptyMap() else expressions.zip(expectedStatuses).toMap()
            if (postTestRun != null) {
                val expectedActionFailures =
                    expected.filterValues { it == ERROR }.keys.map { (original, _) -> original }
                val actionFailures = mutants.filter { it.original in expectedActionFailures }
                val logs = actionFailures.mapNotNull { it.log?.let(output::resolve) }.toSet()
                val message = "Fixture post-test action failed ($postTestRun)"
                requireOutcome(
                    logs.size == expectedActionFailures.size &&
                        actionFailures.all { it.failedTests == null } &&
                        logs.all { it.isFile && it.useLines { lines -> lines.any { line -> message in line } } },
                ) {
                    "$scenario expected each covered mutant to reach the failing post-test action after passing its tests. Got $actionFailures."
                }
            }
            if (scenario == "boolean-return") {
                val expectedBooleanReturns =
                    mapOf(
                        Triple("value < 10", limits, "true") to KILLED,
                        Triple("value < 10", limits, "false") to SURVIVED,
                        Triple("age < 12", limits, "true") to SURVIVED,
                        Triple("age < 12", limits, "false") to KILLED,
                        Triple("temperature < 15", limits, "true") to NO_COVERAGE,
                        Triple("temperature < 15", limits, "false") to NO_COVERAGE,
                    )
                val actualBooleanReturns = mutants.associate {
                    Triple(it.original, it.file, it.replacement) to it.status
                }
                requireOutcome(
                    mutants.size == expectedBooleanReturns.size && actualBooleanReturns == expectedBooleanReturns,
                ) {
                    "$scenario expected $expectedBooleanReturns, got $actualBooleanReturns. See $reportFile."
                }
                val failedTests =
                    mapOf(
                        "value < 10" to listOf("integration.LimitsTest.checksBoundary()[jvm]"),
                        "age < 12" to listOf("integration.LimitsTest.coversChildAge()[jvm]"),
                    )
                val killed = mutants.filter { it.status == KILLED }
                requireOutcome(
                    killed.size == failedTests.size && killed.all { it.failedTests == failedTests[it.original] },
                ) {
                    "$scenario expected killed mutants to fail $failedTests, got $killed."
                }
            } else {
                val actual = mutants.associate { (it.original to it.file) to it.status }
                requireOutcome(mutants.size == expected.size && actual == expected) {
                    "$scenario expected $expected, got $actual. See $reportFile."
                }
                if (scenario == "select-relevant-tests") {
                    val killed = mutants.single { it.status == KILLED }
                    val survived = mutants.single { it.status == SURVIVED }
                    requireOutcome(
                        killed.log.orEmpty().endsWith("-selected.log") && survived.log == "jvm/${survived.id}.log",
                    ) {
                        "$scenario expected a selected kill and a full-suite confirmation of the surviving mutant, got $mutants."
                    }
                }
                val killed = mutants.singleOrNull { it.status == KILLED }
                if (scenario == "failing-baseline" || killed != null) {
                    val actualFailedTests =
                        if (scenario == "failing-baseline") baseline?.failedTests else killed?.failedTests
                    val detected = "integration.LimitsTest.checksBoundary()[jvm]"
                    val detectedAgain = "integration.LimitsTest.checksBoundaryAgain()[jvm]"
                    val failedTests =
                        when (scenario) {
                            "test-process-crash" -> listOf(null)
                            "timeout" -> listOf(listOf("integration.LimitsTest.coversChildAge()[jvm]"))
                            "junit4" -> listOf(listOf("integration.LimitsTest.checksBoundary[jvm]"))
                            "selected-tests-and-operators" ->
                                listOf(listOf("integration.OrderTest.checksDecodedValues()[jvm]"))
                            "fail-fast" -> listOf(listOf(detected), listOf(detectedAgain))
                            "fail-fast-overridden" -> listOf(listOf(detected, detectedAgain))
                            else -> listOf(listOf(detected))
                        }
                    requireOutcome(actualFailedTests in failedTests) {
                        "$scenario expected $failedTests, got $actualFailedTests."
                    }
                }
            }
            val expectedLog =
                when (scenario) {
                    "daemon-crash" -> listOf("Gradle build daemon disappeared unexpectedly")
                    "worker-settings" ->
                        listOf(
                            "Daemon will be stopped at the end of the build",
                            "Task ':shared:jvmTest' is not up-to-date",
                        )
                    else -> emptyList()
                }
            if (expectedLog.isNotEmpty()) {
                val workerLog =
                    output
                        .resolve(checkNotNull(mutants.single { it.original == expressions.first().first }.log))
                        .readText()
                requireOutcome(expectedLog.all { it in workerLog }) {
                    "$scenario expected $expectedLog in the worker log, got:\n$workerLog"
                }
            }
            if (scenario == "failing-finalizer") {
                val console = log.readLines()
                requireOutcome(
                    console.any { it.startsWith("Execution failed for task ':shared:cleanupFixture'") } &&
                        "Baseline log: ${output.resolve("jvm/baseline.log")}" in console,
                ) {
                    "$scenario expected the cause of the failure and the path of the baseline log."
                }
            }
            val leaked = mutatedFiles(output.parentFile)
            requireOutcome(leaked.isEmpty()) { "$scenario wrote mutated code to the normal build output: $leaked." }
            val unmatchedIncludes =
                log.readLines()
                    .filter { it.startsWith("No source file matches these include patterns: ") }
                    .map { it.substringAfter(": ") }
            requireOutcome(
                unmatchedIncludes == if (scenario == "file-patterns") listOf("**/missing/**") else emptyList<String>(),
            ) {
                "$scenario logged unexpected unmatched includes: $unmatchedIncludes."
            }
            val expectedFailure =
                when {
                    ERROR in expectedStatuses -> "Mutation testing failed."
                    scenario == "fail-on-survivors-enabled" -> "Mutation testing found surviving mutants."
                    else -> null
                }
            val expectedExit = if (expectedFailure == null) 0 else 1
            requireOutcome(exitCode == expectedExit && (expectedFailure == null || expectedFailure in log.readText())) {
                "$scenario expected Gradle exit $expectedExit${expectedFailure?.let { " with $it" }.orEmpty()}, got $exitCode."
            }
            if (SURVIVED in expectedStatuses) {
                requireOutcome(">SURVIVED<" in htmlReport.readText()) {
                    "$scenario did not show the survivor in the HTML report."
                }
            }
        }

        fun verifyJvmModule() {
            val jvmReportFile = fixture.resolve("server/build/komutant/report.json")
            Files.deleteIfExists(jvmReportFile.toPath())
            val log = fixture.resolve("build/kotlin-jvm.log")
            val exitCode =
                runFixture(
                    ":server:testMutant",
                    log,
                    listOf("-Pintegration.scenario=kotlin-jvm", "-x", "test"),
                )
            check(exitCode == 0 && jvmReportFile.isFile) {
                "kotlin-jvm expected Gradle exit 0 and a report, got exit $exitCode.\n" +
                    log.readLines().takeLast(30).joinToString("\n")
            }
            val actual =
                readReport(jvmReportFile).targets.mapValues { (_, result) ->
                    result.mutants.map { it.original to it.status }
                }
            val expected = mapOf("jvm" to listOf("bytes < 1000", "millis < 200", "days < 7").zip(standardStatuses))
            check(actual == expected) { "kotlin-jvm expected $expected, got $actual. See $jvmReportFile." }
        }

        fun verifyTestTaskSelection(
            module: String,
            target: String,
            defaultTask: String,
            selectedTask: String,
            options: List<String>,
            override: String,
            original: String,
            testName: String,
            preparationTasks: List<String>,
        ) {
            val mutationOutput = fixture.resolve("$module/build/komutant")
            val log = fixture.resolve("build/test-tasks-$module.log")
            log.parentFile.mkdirs()
            val args = options + "-Pkomutant.targets=$target"
            fun runTask(name: String, extra: List<String>) {
                check(runFixture(":$module:$name", log, args + extra) == 0) {
                    "Expected :$module:$name to pass.\n" + log.readLines().takeLast(30).joinToString("\n")
                }
            }
            fun targetReport() = readReport(mutationOutput.resolve("report.json")).targets.getValue(target)
            fun targetPlan() = readPlan(mutationOutput.resolve("plan.json")).targets.getValue(target)
            fun tasksIn(logPath: String) =
                mutationOutput.resolve(logPath).useLines { lines ->
                    lines
                        .filter { it.startsWith("> Task ") }
                        .map { it.removePrefix("> Task ").substringBefore(' ') }
                        .toSet()
                }
            val defaultTaskPath = ":$module:$defaultTask"
            val selectedTaskPath = ":$module:$selectedTask"

            runTask("testMutant", emptyList())
            check(targetReport().mutants.single { it.original == original }.status == NO_COVERAGE) {
                "Expected $defaultTask to miss $original. See $mutationOutput/report.json."
            }
            check(defaultTaskPath in tasksIn("$target/baseline.log"))

            runTask("planMutant", listOf(override))
            val plannedTests = targetPlan().testTimes.orEmpty().map { it.test }
            check(plannedTests.size == 1 && plannedTests.single().contains(testName)) {
                "Expected only $testName in the plan for $selectedTask, got $plannedTests."
            }

            runTask("testMutant", listOf(override, "-x", selectedTaskPath))
            val report = targetReport()
            val mutant = report.mutants.single { it.original == original }
            check(mutant.status == KILLED) {
                "Expected :$module:$selectedTask to kill $original. See $mutationOutput/report.json."
            }
            val baselines = listOf(report.baseline, report.finalBaseline)
            check(baselines.all { it?.status == BaselineStatus.PASSED })
            val logPaths = (baselines + targetPlan().baseline).map { it?.log } + mutant.log
            for (logPath in logPaths.map { checkNotNull(it) }) {
                val executedTasks = tasksIn(logPath)
                check(selectedTaskPath in executedTasks && defaultTaskPath !in executedTasks) {
                    "Expected $selectedTaskPath and no $defaultTaskPath in $logPath."
                }
            }
            val preparation = tasksIn("$target/build.log")
            val expectedPreparationTasks = preparationTasks.map { ":$module:$it" }
            check(
                preparation.containsAll(expectedPreparationTasks) &&
                    selectedTaskPath !in preparation &&
                    defaultTaskPath !in preparation,
            ) {
                "Expected $expectedPreparationTasks and no test execution in $target/build.log. Got $preparation."
            }
        }

        fun verifyMissingTestTask() {
            val mutationOutput = fixture.resolve("server/build/komutant")
            fileOperations.delete { delete(mutationOutput) }
            val log = fixture.resolve("build/test-tasks-missing.log")
            val exitCode =
                runFixture(
                    ":server:testMutant",
                    log,
                    listOf("-Pintegration.scenario=kotlin-jvm", "-Pintegration.serverTestTask=missing"),
                )
            check(
                exitCode != 0 &&
                    "Task 'missing' was not found." in log.readText() &&
                    listOf("jvm", "work").none { mutationOutput.resolve(it).exists() },
            ) {
                "Expected a missing test task to fail before a worker build. See $log and $mutationOutput."
            }
        }

        fun verifyCompileError() {
            val log = fixture.resolve("build/compile-error.log")
            val exitCode =
                runFixture(
                    ":shared:testMutant",
                    log,
                    listOf("-Pkomutant.targets=jvm", "-Pintegration.scenario=compile-error"),
                )
            val console = log.readLines()
            check(
                exitCode == 1 &&
                    reportFile.isFile &&
                    console.any { it.startsWith("e: ") && "src/broken/kotlin/Broken.kt:1:" in it } &&
                    "Build log: ${output.resolve("jvm/build.log")}" in console,
            ) {
                "compile-error expected Gradle exit 1, a report, the compiler error and the path of the build log, got exit $exitCode.\n" +
                    console.takeLast(30).joinToString("\n")
            }
        }

        fun verifyDependentModule() {
            val log = fixture.resolve("build/dependent-module.log")
            fileOperations.delete { delete(fixture.resolve("support/build")) }
            val exitCode =
                runFixture(
                    ":shared:testMutant",
                    log,
                    listOf(
                        "-Pkomutant.targets=jvm",
                        "-Pintegration.scenario=dependent-module",
                    ),
                )
            val leaked = listOf("shared", "support").flatMap { mutatedFiles(fixture.resolve("$it/build")) }
            val killed = "jvm src/dependentModule/kotlin/Adults.kt:3:41 KILLED" in log.readLines()
            check(exitCode == 0 && killed && leaked.isEmpty()) {
                "dependent-module expected Gradle exit 0, a killed mutant and no mutated code in the normal build output, " +
                    "got exit $exitCode and mutated code in $leaked.\n" +
                    log.readLines().takeLast(30).joinToString("\n")
            }
        }

        fun verifyFixedOutput() {
            val log = fixture.resolve("build/fixed-output.log")
            val exitCode =
                runFixture(
                    ":shared:testMutant",
                    log,
                    listOf("-Pkomutant.targets=jvm", "-Pintegration.scenario=fixed-output"),
                )
            val classes = fixture.resolve("shared/build/fixed-classes")
            check(
                exitCode == 1 &&
                    ":shared:compileKotlinJvm would write mutated code to $classes" in log.readText() &&
                    !classes.exists(),
            ) {
                "fixed-output expected Gradle exit 1 before the mutated code is written, got exit $exitCode.\n" +
                    log.readLines().takeLast(30).joinToString("\n")
            }
        }

        fun verifyConfigurationCacheReuse() {
            val log = fixture.resolve("build/configuration-cache.log")
            fun configure(unrelatedValue: String): Int =
                runFixture(
                    ":shared:help",
                    log,
                    listOf(
                        "--configuration-cache",
                        "-Pintegration.scenario=statuses",
                        "-Pintegration.unrelatedValue=$unrelatedValue",
                    ),
                )

            val exitCodes = listOf(configure("first"), configure("second"))
            check(exitCodes == listOf(0, 0) && "Reusing configuration cache." in log.readLines()) {
                "configuration-cache expected a build with another unrelated property to reuse the configuration cache, got exits $exitCodes.\n" +
                    log.readLines().takeLast(30).joinToString("\n")
            }
        }

        fun verifyPlan(successScenario: String) {
            val planFile = output.resolve("plan.json")
            fun lastRun(): Map<String, String> =
                (listOf("report.json", "report.html").map(output::resolve) + output.resolve("jvm").walk())
                    .filter { it.isFile }
                    .associate { it.relativeTo(output).path to it.readText() }

            val before = lastRun()
            check(before.keys.containsAll(listOf("report.json", "report.html", "jvm/build.log", "jvm/baseline.log"))) {
                "Expected the previous mutation report and logs in $output."
            }

            val planLogs = output.resolve("plan")
            fileOperations.delete { delete(planLogs) }
            Files.createSymbolicLink(planLogs.toPath(), output.toPath())
            try {
                val log = fixture.resolve("build/plan-symbolic-link.log")
                val exitCode =
                    runFixture(
                        ":shared:planMutant",
                        log,
                        listOf("-Pkomutant.targets=jvm", "-Pintegration.scenario=statuses"),
                    )
                check(lastRun() == before) {
                    "plan with a symbolic link changed the last report or its logs. See $output."
                }
                check(exitCode == 1 && "Cannot write plan logs through a symbolic link" in log.readText()) {
                    "Expected plan to refuse a symbolic link with Gradle exit 1, got exit $exitCode. See $log."
                }
            } finally {
                Files.deleteIfExists(planLogs.toPath())
            }

            Files.deleteIfExists(planFile.toPath())
            Files.createSymbolicLink(planFile.toPath(), reportFile.toPath())
            for ((scenario, expectedExit, expectedLines) in
                listOf(
                    Triple(
                        successScenario,
                        0,
                        listOf(
                            "jvm: 2 mutants to run, 1 not reached by the baseline",
                            "  2 (100%)  src/commonMain/kotlin/Limits.kt",
                            "jvm: slowest tests in the baseline",
                        ),
                    ),
                    Triple("failing-baseline", 1, listOf("Baseline log: ${output.resolve("plan/jvm/baseline.log")}")),
                    Triple("compile-error", 1, listOf("Build log: ${output.resolve("plan/jvm/build.log")}")),
                )) {
                val log = fixture.resolve("build/plan-$scenario.log")
                val exitCode = runFixture(":shared:planMutant", log, listOf("-Pintegration.scenario=$scenario"))
                val console = log.readLines()
                check(exitCode == expectedExit && console.containsAll(expectedLines)) {
                    "plan expected Gradle exit $expectedExit and $expectedLines for $scenario, got exit $exitCode.\n" +
                        console.takeLast(30).joinToString("\n")
                }
                check(planFile.isFile && !Files.isSymbolicLink(planFile.toPath())) {
                    "Expected a standalone $planFile for $scenario."
                }
                val plan = readPlan(planFile)
                check(
                    plan.schemaVersion == 1 &&
                        plan.complete &&
                        plan.requestedTargets == listOf("jvm") &&
                        plan.targets.keys == setOf("jvm"),
                ) {
                    "Unexpected plan metadata for $scenario. See $planFile."
                }
                val jvm = plan.targets.getValue("jvm")
                if (scenario == successScenario) {
                    val slowTest = Regex(""" +\d+\.\d{3}s  integration\.LimitsTest\.checksBoundary""")
                    check(console.any(slowTest::matches)) {
                        "Expected plan to show the time of LimitsTest.checksBoundary. See $log."
                    }
                    val hasBoundaryTime =
                        jvm.testTimes.orEmpty().any {
                            it.test == "integration.LimitsTest.checksBoundary" && it.milliseconds >= 0
                        }
                    check(
                        jvm.baseline?.status == BaselineStatus.PASSED &&
                            jvm.mutantsByFile == mapOf("src/commonMain/kotlin/Limits.kt" to 2) &&
                            jvm.noCoverageCount == 1 &&
                            hasBoundaryTime,
                    ) {
                        "Expected counts and baseline test timings for $scenario. See $planFile."
                    }
                } else {
                    val failureLog = if (scenario == "compile-error") jvm.manifestError?.log else jvm.baseline?.log
                    val expectedLog = if (scenario == "compile-error") "plan/jvm/build.log" else "plan/jvm/baseline.log"
                    check(
                        failureLog == expectedLog &&
                            output.resolve(expectedLog).isFile &&
                            jvm.mutantsByFile == null &&
                            jvm.testTimes == null,
                    ) {
                        "Expected failure details for $scenario. See $planFile."
                    }
                }
                check(!planLogs.resolve("macosArm64").exists()) {
                    "plan created logs for the unselected macosArm64 target. See $planLogs."
                }
                check(lastRun() == before) { "plan changed the last report or its logs for $scenario. See $output." }
            }
        }

        fun verifyDiffBase() {
            val project = diffFixture.resolve("integration-test")
            // Unlike File.deleteRecursively, this does not follow the links below
            fileOperations.delete { delete(diffFixture) }
            fileOperations.copy {
                from(fixture) { exclude("**/build/", "**/.gradle/", "**/.kotlin/") }
                into(project)
            }
            val linkedBuild = diffFixture.resolve("build").apply { mkdirs() }
            repositories.forEach { Files.createSymbolicLink(linkedBuild.resolve(it.name).toPath(), it.toPath()) }
            Files.createSymbolicLink(diffFixture.resolve("gradle").toPath(), versionCatalogs.toPath())

            fun git(vararg arguments: String): String {
                val settings =
                    listOf(
                        "user.name=Fixture",
                        "user.email=fixture@example.com",
                        "commit.gpgsign=false",
                        "core.hooksPath=/dev/null",
                    )
                val result = ByteArrayOutputStream()
                execOperations.exec {
                    workingDir = project
                    commandLine(listOf("git") + settings.flatMap { listOf("-c", it) } + arguments)
                    // In a Git hook, these can point to the repository of this build
                    setEnvironment(getEnvironment() - setOf("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE"))
                    standardOutput = result
                }
                return result.toString().trim()
            }
            project.resolve(".gitignore").writeText("build/\n.gradle/\n.kotlin/\n")
            git("init", "-q")
            git("add", ".")
            git("commit", "-q", "-m", "Fixture")
            git("branch", "base")
            val mergeBase = git("rev-parse", "HEAD")

            val diffOutput = project.resolve("shared/build/komutant")
            val diffOptions =
                listOf("-Pkomutant.targets=jvm", "-Pkomutant.diffBase=base", "-Pintegration.scenario=serialization")
            val expectedLineDiff = Diff(base = "base", mergeBase = mergeBase, scope = "line")
            fun verifyDiff(
                case: String,
                summary: String,
                expectedStatuses: Map<Pair<String, String>, MutantStatus>?,
                scopeOption: List<String> = emptyList(),
                expectedDiff: Diff = expectedLineDiff,
            ) {
                val log = fixture.resolve("build/diff-$case.log")
                val exitCode =
                    runFixture(
                        ":shared:testMutant",
                        log,
                        diffOptions + scopeOption,
                        project,
                        mapOf("GIT_DIR" to project.resolve(".git").path),
                    )
                fun requireOutcome(condition: Boolean, mismatch: () -> String) {
                    check(condition) { "diff-$case: ${mismatch()}\n" + log.readLines().takeLast(30).joinToString("\n") }
                }
                val diffReport = diffOutput.resolve("report.json")
                requireOutcome(exitCode == 0 && diffReport.isFile) {
                    "Expected Gradle exit 0 and a report, got exit $exitCode."
                }
                val report = readReport(diffReport)
                requireOutcome(report.diff == expectedDiff) { "Expected the diff $expectedDiff, got ${report.diff}." }
                requireOutcome(log.readLines().any { it.startsWith(summary) }) {
                    "Expected a log line that starts with: $summary"
                }
                val actual =
                    report.targets.mapValues { (_, target) ->
                        target.baseline?.status to target.mutants.associate { (it.original to it.file) to it.status }
                    }
                val expected =
                    if (expectedStatuses == null) emptyMap()
                    else mapOf("jvm" to (BaselineStatus.PASSED to expectedStatuses))
                requireOutcome(actual == expected) { "Expected $expected, got $actual. See $diffReport." }
            }

            verifyDiff(
                "no-change",
                "No mutants were selected because no line in a Kotlin source file",
                expectedStatuses = null,
            )
            val planLog = fixture.resolve("build/diff-plan-no-change.log")
            val planExit =
                runFixture(
                    ":shared:planMutant",
                    planLog,
                    diffOptions,
                    project,
                    mapOf("GIT_DIR" to project.resolve(".git").path),
                )
            val planFile = diffOutput.resolve("plan.json")
            check(planExit == 0 && planFile.isFile) { "Expected a plan for an unchanged diff. See $planLog." }
            val plan = readPlan(planFile)
            check(plan.complete && plan.targets.isEmpty() && plan.diff == expectedLineDiff) {
                "Expected a complete plan with no targets for an unchanged diff. See $planFile."
            }
            check(!diffOutput.resolve("jvm").exists() && !diffOutput.resolve("work").exists()) {
                "Expected no worker build without a changed line. See $diffOutput."
            }

            val order = "src/serialization/kotlin/Order.kt"
            val orderSource = project.resolve("shared/$order")
            val orderMutants = mapOf(("quantity > 0" to order) to KILLED, ("require(quantity > 0)" to order) to KILLED)
            orderSource.appendText("// Changed\n")
            project.resolve("shared/src/jvmTest/kotlin/LimitsTest.kt").appendText("// Changed\n")
            verifyDiff("other-line", "No mutants were selected because the Kotlin source lines changed", emptyMap())
            verifyDiff(
                "file-scope",
                "Selected only the mutants in Kotlin source files",
                orderMutants,
                listOf("-Pkomutant.diffScope=file"),
                expectedLineDiff.copy(scope = "file"),
            )
            git("checkout", "-q", ".")

            orderSource.writeText(
                orderSource.readText().replace("require(quantity > 0)", "require(quantity > 0) // Changed"),
            )
            verifyDiff("changed-line", "Selected only the mutants on Kotlin source lines changed", orderMutants)
        }

        if (requested == null || requested == "test-tasks") {
            verifyTestTaskSelection(
                "server",
                "jvm",
                "test",
                "integrationTest",
                listOf("-Pintegration.scenario=kotlin-jvm"),
                "-Pintegration.serverTestTask=integrationTest",
                "days < 7",
                "checksDaysBoundary",
                listOf("compileIntegrationTestKotlin", "generateIntegrationResource"),
            )
            verifyTestTaskSelection(
                "shared",
                "desktop",
                "desktopTest",
                "desktopIntegrationTest",
                listOf("-Pintegration.scenario=named-test-task"),
                "-Pintegration.desktopTestTask=desktopIntegrationTest",
                "temperature < 15",
                "checksCoolBoundary",
                listOf("compileIntegrationTestKotlinDesktop"),
            )
            verifyMissingTestTask()
            logger.lifecycle("Passed Gradle integration case test-tasks.")
            if (requested == "test-tasks") return@doLast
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
            if (scenario == "statuses" || scenario == "cross-target") {
                verifyPlan(scenario)
                logger.lifecycle("Passed Gradle integration case plan.")
            }
        }

        verifyJvmModule()
        logger.lifecycle("Passed Gradle integration case kotlin-jvm.")

        verifyCompileError()
        logger.lifecycle("Passed Gradle integration case compile-error.")
        verifyDependentModule()
        logger.lifecycle("Passed Gradle integration case dependent-module.")
        verifyFixedOutput()
        logger.lifecycle("Passed Gradle integration case fixed-output.")
        verifyConfigurationCacheReuse()
        logger.lifecycle("Passed Gradle integration case configuration-cache.")

        verifyDiffBase()
        logger.lifecycle("Passed Gradle integration case diff-base.")

        for ((option, expectSkippedPlatform) in
            listOf(
                "-Pkomutant.targets=jvm" to false,
                "-Pintegration.platforms=JVM,MACOS_ARM64" to true,
            )) {
            val platformLog = fixture.resolve("build/platform-options-$expectSkippedPlatform.log")
            val exitCode =
                runFixture(":shared:planMutant", platformLog, listOf("-Pintegration.scenario=platform-options", option))
            val console = platformLog.readLines()
            val warnings = console.filter { it.startsWith("Skipping mutation platforms") }
            val expected =
                if (expectSkippedPlatform) listOf("Skipping mutation platforms with no runnable target: [MACOS_ARM64]")
                else emptyList()
            check(
                exitCode == 0 &&
                    "jvm: 2 mutants to run, 1 not reached by the baseline" in console &&
                    warnings == expected,
            ) {
                "$option expected a successful JVM plan and warnings $expected. See $platformLog.\n" +
                    console.takeLast(30).joinToString("\n")
            }
        }
        logger.lifecycle("Passed Gradle integration case platform-options.")

        val log = fixture.resolve("build/invalid-option.log")
        val exitCode =
            runFixture(":shared:testMutant", log, listOf("-Pkomutant.targets=js", "-Pintegration.scenario=statuses"))
        check(exitCode == 1 && "Invalid value for -Pkomutant.targets: js" in log.readText() && !reportFile.exists()) {
            "Expected an invalid option to fail and to remove the earlier report. See $log."
        }
        logger.lifecycle("Passed Gradle integration case invalid-option.")
    }
}
