package com.jsoizo.komutant.configuration

import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.process.ExecOutput

internal enum class DiffScope(val id: String) {
    LINE("line"),
    FILE("file"),
}

internal data class SourceDiff(
    val base: String,
    val mergeBase: String,
    val scope: DiffScope,
    val changedLines: ChangedLines,
)

// --relative would hide the old path of a file that moved from another module
private val LINE_DIFF =
    arrayOf(
        "-c",
        "core.quotePath=false",
        "-c",
        "diff.relative=false",
        "diff",
        "--unified=0",
        "--inter-hunk-context=0",
        "--find-renames",
        "-l1000",
        "--diff-algorithm=default",
        "--indent-heuristic",
        "--diff-filter=d",
        "--text",
        "--no-ext-diff",
        "--no-textconv",
        "--no-color",
        "--no-prefix",
    )
private const val KOTLIN_FILES = ":(top)*.kt"

internal fun sourceDiff(project: Project, base: String, scope: DiffScope): SourceDiff {
    fun git(vararg arguments: String): ExecOutput =
        project.providers.exec { spec ->
            spec.workingDir = project.projectDir
            spec.commandLine("git", *arguments)
            // Git sets GIT_DIR in the hooks of a linked worktree and would then take the module for the root of the
            // worktree. GIT_DIFF_OPTS overrides --unified, and the others turn off the wildcard in KOTLIN_FILES.
            spec.environment =
                spec.environment -
                    setOf(
                        "GIT_DIR",
                        "GIT_WORK_TREE",
                        "GIT_INDEX_FILE",
                        "GIT_DIFF_OPTS",
                        "GIT_LITERAL_PATHSPECS",
                        "GIT_GLOB_PATHSPECS",
                        "GIT_NOGLOB_PATHSPECS",
                    )
            spec.isIgnoreExitValue = true
        }

    fun fail(problem: String): Nothing =
        throw GradleException(
            "Could not find the files changed since -P$DIFF_BASE_PROPERTY=$base: $problem\n" +
                "If the history is missing, run `git fetch --unshallow`, or set `fetch-depth: 0` for actions/checkout.",
        )

    fun ExecOutput.textOrFail(): String {
        if (result.get().exitValue != 0) fail(standardError.asBytes.get().decodeToString().trim())
        return standardOutput.asBytes.get().decodeToString()
    }

    val search = git("merge-base", "--end-of-options", "HEAD", base)
    if (search.result.get().exitValue == 1) fail("HEAD and $base have no merge base.")
    val mergeBase = search.textOrFail().trim()
    // The manifest has canonical paths, while Git can keep the old case of a renamed file on macOS
    val root = project.projectDir.canonicalFile

    fun wholeFiles(paths: ExecOutput): List<Pair<File, IntRange>> =
        paths
            .textOrFail()
            .split('\u0000')
            .filter { it.endsWith(".kt") }
            .map { root.resolve(it).canonicalFile to WHOLE_FILE }

    val tracked =
        when (scope) {
            DiffScope.FILE ->
                wholeFiles(
                    git("diff", "--name-only", "-z", "--no-renames", "--diff-filter=d", "--relative", mergeBase),
                )
            DiffScope.LINE -> {
                val repository = File(git("rev-parse", "--show-toplevel").textOrFail().removeSuffix("\n"))
                changedLinesByPath(git(*LINE_DIFF, mergeBase, "--", KOTLIN_FILES).textOrFail())
                    .map { (path, lines) -> repository.resolve(path).canonicalFile to lines }
                    .filter { (file) -> file.startsWith(root) }
            }
        }
    val untracked = wholeFiles(git("ls-files", "-z", "--others", "--exclude-standard"))
    val rangesByFile =
        (tracked + untracked).groupBy(
            { (file) -> file.relativeTo(root).invariantSeparatorsPath },
            { (_, lines) -> lines },
        )
    return SourceDiff(base, mergeBase, scope, ChangedLines(rangesByFile))
}
