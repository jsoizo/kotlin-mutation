package com.jsoizo.komutant.result

import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.contract.MutationManifest
import com.jsoizo.komutant.contract.SkippedMutation
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class ManifestFileTest {
    @TempDir lateinit var directory: File

    private val first =
        """{"id":1,"mutation":{"file":"Logic.kt","line":1,"column":5,"endLine":1,"endColumn":10,""" +
            """"mutatorName":"EqualityOperator","original":"a < b","replacement":"a <= b"}}"""
    private val second = first.replace("\"id\":1", "\"id\":2")

    @Test
    fun readsAValidManifest() {
        assertEquals(listOf(1, 2), assertIs<ManifestFile.Valid>(read(first, second)).manifest.mutations.map { it.id })
    }

    @Test
    fun readsAManifestWithSkippedMutations() {
        val file = directory.resolve("jvm.json")
        file.writeText(
            """{"skippedSources":[],"mutations":[$first],"skippedMutations":[{"file":"Logic.kt","line":3,"column":9}]}""",
        )

        assertEquals(
            listOf(SkippedMutation("Logic.kt", 3, 9)),
            assertIs<ManifestFile.Valid>(readManifest(file)).manifest.skippedMutations,
        )
    }

    @Test
    fun namesTheFirstPlacesWithSkippedMutations() {
        fun warning(count: Int, changedLines: ChangedLines? = null): String? {
            val skipped = List(count) { SkippedMutation("Logic.kt", it + 1, 5) } + SkippedMutation("Price.kt", 1, 1)
            return MutationManifest(emptyList(), skippedSources = emptyList(), skippedMutations = skipped)
                .skippedMutationsWarning("jvm", changedLines)
        }
        val reason =
            "jvm skipped some mutations, because Komutant does not recognize how `?.`, `?:`, `&&`, or `||` was compiled there: "
        val firstTen = (1..10).joinToString(", ") { "Logic.kt:$it:5" }

        assertEquals(reason + "Logic.kt:1:5, Price.kt:1:1", warning(1))
        assertEquals("$reason$firstTen, and 2 more", warning(11))
        assertEquals(reason + firstTen, warning(10, ChangedLines(mapOf("Logic.kt" to listOf(1..10)))))
        assertEquals(null, warning(10, ChangedLines(mapOf("Audit.kt" to listOf(1..10)))))
    }

    @Test
    fun rejectsRecordsMissingAMutationField() {
        for (field in listOf("endLine", "endColumn", "mutatorName", "original", "replacement")) {
            val incomplete = first.replace(Regex(""",\s*"$field":(\d+|"[^"]*")"""), "")

            assertTrue(field in rejectionCause(incomplete), field)
        }
    }

    @Test
    fun rejectsInvalidRecords() {
        val causes =
            mapOf(
                second.replace("\"id\":2", "\"id\":1") to "duplicate mutant id: 1",
                second.replace("\"id\":2", "\"id\":0") to "non-positive mutant id: 0",
                second.replace("\"endColumn\":10", "\"endColumn\":-1") to "mutant 2 has a non-positive source position",
                second.replace("Logic.kt", "") to "mutant 2 has an empty field",
                second.replace("a < b", "") to "mutant 2 has an empty field",
            )
        for ((record, cause) in causes) assertEquals(cause, rejectionCause(first, record))
    }

    @Test
    fun rejectsInvalidSkippedMutations() {
        val cases =
            mapOf(
                """{"file":"","line":3,"column":9}""" to "skipped mutation has an empty file",
                """{"file":"Logic.kt","line":0,"column":9}""" to
                    "skipped mutation in Logic.kt has a non-positive source position",
                """{"file":"Logic.kt","line":3,"column":-1}""" to
                    "skipped mutation in Logic.kt has a non-positive source position",
            )
        for ((skipped, cause) in cases) {
            val file = directory.resolve("jvm.json")
            file.writeText("""{"skippedSources":[],"mutations":[$first],"skippedMutations":[$skipped]}""")
            val invalid = assertIs<ManifestFile.Invalid>(readManifest(file))
            assertEquals("The mutation manifest file is invalid.", invalid.summary)
            assertEquals(cause, invalid.cause)
        }
    }

    private fun rejectionCause(vararg records: String): String {
        val invalid = assertIs<ManifestFile.Invalid>(read(*records))
        assertEquals("The mutation manifest file is invalid.", invalid.summary)
        return invalid.cause
    }

    private fun read(vararg records: String): ManifestFile =
        readManifest(
            directory.resolve("jvm.json").apply {
                writeText("""{"skippedSources":[],"mutations":[${records.joinToString(",")}]}""")
            },
        )
}
