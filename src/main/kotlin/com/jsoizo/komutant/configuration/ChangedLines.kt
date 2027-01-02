package com.jsoizo.komutant.configuration

internal val WHOLE_FILE = 1..Int.MAX_VALUE

internal data class ChangedLines(private val rangesByFile: Map<String, List<IntRange>>) {
    fun isEmpty(): Boolean = rangesByFile.isEmpty()

    fun overlap(file: String, lines: IntRange): Boolean =
        rangesByFile[file].orEmpty().any { it.first <= lines.last && lines.first <= it.last }
}

/** Reads the output of `git diff --unified=0 --no-prefix`, where every line of a source file starts with `+` or `-`. */
internal fun changedLinesByPath(patch: String): List<Pair<String, IntRange>> =
    "\n$patch".split("\ndiff --git ").drop(1).flatMap { fileDiff ->
        val lines = fileDiff.split('\n')
        val path = lines.firstOrNull { it.startsWith("+++ ") }?.removePrefix("+++ ")?.unquotedPath()
        if (path == null) emptyList() else lines.mapNotNull(HUNK::find).map { path to it.changedLines() }
    }

private val HUNK = Regex("""^@@ -\S+ \+(\d+)(?:,(\d+))? @@""")

private fun MatchResult.changedLines(): IntRange {
    val (start, count) = destructured
    val first = start.toInt()
    return when (count) {
        "" -> first..first
        "0" -> first..first + 1
        else -> first..<first + count.toInt()
    }
}

private val QUOTED_CHARACTER = Regex("""\\([0-7]{3}|.)""")
private val CONTROL_CHARACTERS =
    mapOf("a" to "\u0007", "b" to "\b", "t" to "\t", "n" to "\n", "v" to "\u000B", "f" to "\u000C", "r" to "\r")

private fun String.unquotedPath(): String {
    // Git adds a tab after a path with spaces
    val path = removeSuffix("\t")
    if (!path.startsWith('"')) return path
    return path.removeSurrounding("\"").replace(QUOTED_CHARACTER) { match ->
        val (code) = match.destructured
        CONTROL_CHARACTERS[code] ?: code.toIntOrNull(8)?.toChar()?.toString() ?: code
    }
}
