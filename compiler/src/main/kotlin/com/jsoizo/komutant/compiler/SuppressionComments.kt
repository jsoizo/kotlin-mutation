package com.jsoizo.komutant.compiler

import com.jsoizo.komutant.MutationOperator

internal sealed interface SuppressionComment

internal class Suppression(private val line: SourceRange, private val operators: List<MutationOperator>) :
    SuppressionComment {
    fun suppresses(mutant: Mutant, operator: MutantFinder): Boolean =
        mutant.range.start in line.start..<line.end && operators.any { it.finder === operator }
}

internal class InvalidSuppression(val comment: SourceRange, val problem: String) : SuppressionComment

private const val MARKER = "komutant:"
private val disableNextLine = Regex("""disable-next-line(?:\s+(.*))?""")

internal fun SourceText.suppressionComments(): List<SuppressionComment> =
    lineComments().mapNotNull { comment ->
        val content = textOf(comment).removePrefix("//").trim()
        if (content.startsWith(MARKER)) parseSuppression(comment, content.removePrefix(MARKER).trim()) else null
    }

private fun SourceText.parseSuppression(comment: SourceRange, instruction: String): SuppressionComment? {
    val match =
        disableNextLine.matchEntire(instruction)
            ?: return InvalidSuppression(
                comment,
                "Expected 'disable-next-line' after '$MARKER', but found '$instruction'",
            )
    val ids = match.groups[1]?.value?.split(',')?.map { it.trim() }
    val operators =
        ids?.map { id ->
            MutationOperator.fromId(id)
                ?: return InvalidSuppression(
                    comment,
                    if (id.isEmpty()) "Empty mutation operator ID in '$MARKER $instruction'"
                    else "Unknown mutation operator '$id' in '$MARKER $instruction'",
                )
        } ?: MutationOperator.entries
    return nextLineWithCode(after = comment)?.let { Suppression(it, operators) }
}
