package com.jsoizo.komutant.configuration

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

class SourceDiffTest {
    @TempDir lateinit var directory: File

    private val repository
        get() = directory.resolve("repository").apply { mkdirs() }

    private val module
        get() = repository.resolve("module")

    @Test
    fun collectsCommittedStagedUnstagedAndUntrackedChanges() {
        val base = createRepository("Committed.kt", "Staged.kt", "Unstaged.kt", "Unchanged.kt")
        write("Committed.kt", "changed")
        commit()
        write("Staged.kt", "changed")
        git("add", ".")
        write("Unstaged.kt", "changed")
        write("src/Untracked.kt", "new")

        fun expected(scope: DiffScope, tracked: IntRange) =
            SourceDiff(
                "base",
                base,
                scope,
                ChangedLines(
                    listOf("Committed.kt", "Staged.kt", "Unstaged.kt").associateWith { listOf(tracked) } +
                        ("src/Untracked.kt" to listOf(WHOLE_FILE)),
                ),
            )
        assertEquals(expected(DiffScope.LINE, tracked = 1..1), diff())
        assertEquals(expected(DiffScope.FILE, tracked = WHOLE_FILE), diff(scope = DiffScope.FILE))
    }

    @Test
    fun treatsARenamedFileAsAddedInFileScopeAndLeavesOutADeletedFile() {
        createRepository("Old.kt", "Deleted.kt", "DeletedLater.kt")
        git("mv", "module/Old.kt", "module/New.kt")
        git("rm", "-q", "module/Deleted.kt")
        commit()
        module.resolve("DeletedLater.kt").delete()

        assertEquals(wholeFiles("New.kt"), diff(scope = DiffScope.FILE).changedLines)
    }

    @Test
    fun usesTheFileNameOnDiskIfOnlyItsCaseChanged() {
        createRepository("Route.kt")
        module.resolve("Route.kt").renameTo(module.resolve("route.kt"))
        write("route.kt", "changed")

        assertEquals(listOf(1), changedLinesIn("route.kt"))
        assertEquals(wholeFiles("route.kt"), diff(scope = DiffScope.FILE).changedLines)
    }

    @Test
    fun leavesOutIgnoredFilesOtherModulesAndOtherFileTypes() {
        createRepository("Logic.kt")
        repository.resolve(".gitignore").writeText("generated/\n")
        write("generated/Generated.kt", "new")
        write("build.gradle.kts", "new")
        write("Logic.java", "new")
        repository.resolve("other").mkdirs()
        repository.resolve("other/Tracked.kt").writeText("new")
        git("add", "other")
        repository.resolve("other/Untracked.kt").writeText("new")

        for (scope in DiffScope.entries) assertTrue(diff(scope = scope).changedLines.isEmpty(), "$scope")
    }

    @Test
    fun readsPathsWithSpacesAndNonAsciiText() {
        createRepository("価格 表.kt")
        write("価格 表.kt", "changed")
        write("src/新しい 価格.kt", "new")

        assertEquals(
            ChangedLines(mapOf("価格 表.kt" to listOf(1..1), "src/新しい 価格.kt" to listOf(WHOLE_FILE))),
            diff().changedLines,
        )
        assertEquals(wholeFiles("価格 表.kt", "src/新しい 価格.kt"), diff(scope = DiffScope.FILE).changedLines)
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun readsPathsThatGitQuotes() {
        val names = listOf("\"価格\" 表.kt", "a\\101.kt", "tab\t.kt", "bell\u0007.kt", "escape\u001B.kt")
        createRepository(*names.toTypedArray())
        names.forEach { write(it, "changed") }

        assertEquals(ChangedLines(names.associateWith { listOf(1..1) }), diff().changedLines)
    }

    @Test
    fun countsEditedLinesAndTheLinesAroundADeletion() {
        val original = (1..9).map { "line $it" }
        val edits =
            listOf(
                original.map { if (it == "line 4") "edited" else it } to listOf(4),
                original.flatMap { if (it == "line 4") listOf(it, "added", "added too") else listOf(it) } to
                    listOf(5, 6),
                original - setOf("line 4", "line 5") to listOf(3, 4),
                original - "line 1" to listOf(1),
                original - "line 9" to listOf(8),
                original.filterNot { it == "line 2" }.map { if (it == "line 8") "edited" else it } to listOf(1, 2, 7),
            )
        createRepository()
        writeLines("Logic.kt", original)
        commit()
        git("branch", "-f", "base")

        for ((edited, changed) in edits) {
            writeLines("Logic.kt", edited)
            assertEquals(changed, changedLinesIn("Logic.kt"), "$edited")
        }
    }

    @Test
    fun countsAllLinesOfAnAddedFileButOnlyTheEditedLinesOfAMovedFile() {
        val original = (1..9).map { "line $it" }
        createRepository()
        listOf("Renamed.kt", "Untouched.kt", "../other/Moved.kt").forEach { writeLines(it, original) }
        commit()
        git("branch", "-f", "base")
        git("mv", "module/Renamed.kt", "module/Price.kt")
        git("mv", "module/Untouched.kt", "module/Same.kt")
        git("mv", "other/Moved.kt", "module/Moved.kt")
        writeLines("Price.kt", original + "added")
        writeLines("Moved.kt", listOf("edited") + original.drop(1))
        writeLines("Added.kt", listOf("one", "two", "three"))
        commit()

        assertEquals(listOf(10), changedLinesIn("Price.kt"))
        assertEquals(listOf(1), changedLinesIn("Moved.kt"))
        assertEquals(listOf(1, 2, 3), changedLinesIn("Added.kt"))
        assertEquals(emptyList(), changedLinesIn("Same.kt"))
    }

    @Test
    fun countsAllLinesOfACopiedFile() {
        val original = (1..9).map { "line $it" }
        createRepository()
        writeLines("Logic.kt", original)
        commit()
        git("branch", "-f", "base")
        git("config", "diff.renames", "copies")
        writeLines("Logic.kt", original + "added")
        writeLines("Copy.kt", original)
        commit()

        assertEquals((1..9).toList(), changedLinesIn("Copy.kt"))
        assertEquals(listOf(10), changedLinesIn("Logic.kt"))
    }

    @Test
    fun selectsNoLinesIfAFileWasOnlyRenamed() {
        createRepository("Old.kt")
        git("mv", "module/Old.kt", "module/New.kt")
        commit()

        assertTrue(diff().changedLines.isEmpty())
    }

    @Test
    fun ignoresSourceTextThatLooksLikeADiff() {
        createRepository("Logic.kt")
        writeLines(
            "Logic.kt",
            listOf("++ Other.kt", "@@ -1 +40 @@", "diff --git Other.kt Other.kt", "text\r@@ -1 +50 @@"),
        )

        assertEquals(ChangedLines(mapOf("Logic.kt" to listOf(1..4))), diff().changedLines)
    }

    @Test
    fun doesNotDependOnGitConfigurationAndAttributes() {
        val original = (1..9).map { "line $it" }
        createRepository()
        writeLines("Old.kt", original)
        writeLines("../other/Moved.kt", original.map { "other $it" })
        writeLines("Reordered.kt", listOf("x", "x", "unique", "x", "x"))
        fun test(name: String) = listOf("@Test", "fun $name() {", "}", "")
        writeLines("Inserted.kt", test("a") + test("c"))
        commit()
        git("branch", "-f", "base")
        git("mv", "module/Old.kt", "module/価格.kt")
        git("mv", "other/Moved.kt", "module/Moved.kt")
        writeLines("価格.kt", original.map { if (it in setOf("line 3", "line 5")) "edited" else it })
        writeLines("Reordered.kt", listOf("unique", "x", "x", "x", "x"))
        writeLines("Inserted.kt", test("a") + test("b") + test("c"))
        commit()
        val expected =
            ChangedLines(
                mapOf(
                    "価格.kt" to listOf(3..3, 5..5),
                    "Reordered.kt" to listOf(1..1, 3..4),
                    "Inserted.kt" to listOf(5..8),
                ),
            )
        assertEquals(expected, diff().changedLines)

        val settings =
            mapOf(
                "diff.noprefix" to "false",
                "diff.mnemonicPrefix" to "true",
                "diff.external" to "false",
                "diff.custom.command" to "false",
                "diff.custom.textconv" to "echo",
                "diff.renames" to "false",
                "diff.relative" to "true",
                "diff.interHunkContext" to "5",
                "diff.context" to "5",
                "diff.algorithm" to "patience",
                "diff.indentHeuristic" to "false",
                "color.ui" to "always",
                "core.quotePath" to "true",
            )
        settings.forEach { (name, value) -> git("config", name, value) }
        for (attribute in listOf("binary", "-diff", "diff=custom")) {
            repository.resolve(".gitattributes").writeText("*.kt $attribute\n")
            assertEquals(expected, diff().changedLines, attribute)
        }
    }

    @Test
    fun readsTheChangesOfALinkedWorktree() {
        createRepository("Logic.kt")
        val worktree = directory.resolve("worktree")
        git("worktree", "add", "-q", "-b", "linked", worktree.path)
        write("Logic.kt", "changed in the main worktree")
        worktree.resolve("module/Price.kt").writeText("// new\n")

        for (scope in DiffScope.entries) {
            val linked = diff(projectDir = worktree.resolve("module"), scope = scope)
            assertEquals(wholeFiles("Price.kt"), linked.changedLines, "$scope")
        }
    }

    @Test
    fun leavesOutCommitsMadeOnlyOnTheBaseBranch() {
        val branchPoint = createRepository("Logic.kt", "Price.kt")
        write("Logic.kt", "changed")
        commit()
        git("switch", "-q", "base")
        write("Price.kt", "changed on the base branch")
        commit()
        git("switch", "-q", "work")

        assertEquals(
            SourceDiff("base", branchPoint, DiffScope.LINE, ChangedLines(mapOf("Logic.kt" to listOf(1..1)))),
            diff(),
        )
    }

    @Test
    fun explainsHowToGetTheHistoryIfThereIsNoMergeBase() {
        createRepository("Logic.kt")
        write("Logic.kt", "changed")
        commit()
        git("switch", "-q", "base")
        write("Logic.kt", "changed on the base branch")
        commit()
        val shallow = directory.resolve("shallow")
        git(
            "clone",
            "-q",
            "--depth=1",
            "--no-single-branch",
            "--branch=work",
            "file://${repository.path}",
            shallow.path,
        )

        assertEquals(
            "Could not find the files changed since -Pkomutant.diffBase=origin/base: " +
                "HEAD and origin/base have no merge base.\n$HISTORY_HINT",
            assertFailsWith<GradleException> { diff("origin/base", shallow.resolve("module")) }.message,
        )
    }

    @Test
    fun reportsTheErrorOfGit() {
        createRepository("Logic.kt")
        val outside = directory.resolve("outside").apply { mkdirs() }

        for ((base, projectDir, error) in
            listOf(
                Triple("missing", module, "missing"),
                Triple("--all", module, "--all"),
                Triple("base", outside, "not a git repository"),
            )) {
            val message = assertFailsWith<GradleException>(base) { diff(base, projectDir) }.message.orEmpty()
            assertContains(
                message,
                Regex("""^Could not find the files changed since -Pkomutant\.diffBase=$base: fatal: .*$error"""),
            )
            assertContains(message, HISTORY_HINT)
        }
    }

    private fun diff(
        base: String = "base",
        projectDir: File = module,
        scope: DiffScope = DiffScope.LINE,
    ): SourceDiff = sourceDiff(ProjectBuilder.builder().withProjectDir(projectDir).build(), base, scope)

    private fun changedLinesIn(file: String): List<Int> {
        val changedLines = diff().changedLines
        return (1..module.resolve(file).readLines().size).filter { changedLines.overlap(file, it..it) }
    }

    private fun wholeFiles(vararg files: String) = ChangedLines(files.associateWith { listOf(WHOLE_FILE) })

    private fun createRepository(vararg files: String): String {
        git("init", "-q")
        git("symbolic-ref", "HEAD", "refs/heads/base")
        files.forEach { write(it, "original") }
        commit()
        git("switch", "-q", "-c", "work")
        return git("rev-parse", "HEAD").trim()
    }

    private fun write(path: String, text: String) = writeLines(path, listOf("// $path: $text"))

    private fun writeLines(path: String, lines: List<String>) =
        module.resolve(path).run {
            parentFile.mkdirs()
            writeText(lines.joinToString("") { "$it\n" })
        }

    private fun commit() {
        git("add", ".")
        git("commit", "-q", "--allow-empty", "-m", "Change")
    }

    private fun git(vararg arguments: String): String {
        val settings =
            listOf("user.name=Test", "user.email=test@example.com", "commit.gpgsign=false", "core.hooksPath=/dev/null")
        val process =
            ProcessBuilder(listOf("git") + settings.flatMap { listOf("-c", it) } + arguments)
                .directory(repository)
                .redirectErrorStream(true)
                .apply { environment().keys.removeAll(setOf("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE")) }
                .start()
        val output = process.inputStream.reader().readText()
        check(process.waitFor() == 0) { "git ${arguments.toList()} failed: $output" }
        return output
    }

    private companion object {
        const val HISTORY_HINT =
            "If the history is missing, run `git fetch --unshallow`, or set `fetch-depth: 0` for actions/checkout."
    }
}
