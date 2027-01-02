package com.jsoizo.komutant.result

import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.contract.MutationManifest
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlinx.serialization.json.Json

internal sealed interface ManifestFile {
    data class Valid(val manifest: MutationManifest) : ManifestFile

    data class Invalid(val summary: String, val cause: String) : ManifestFile
}

internal fun MutationManifest.skippedMutationsWarning(name: String, changedLines: ChangedLines?): String? {
    val skipped = skippedMutations.filter { changedLines == null || changedLines.overlap(it.file, it.line..it.line) }
    if (skipped.isEmpty()) return null
    val places = skipped.take(10).joinToString(", ") { "${it.file}:${it.line}:${it.column}" }
    val more = if (skipped.size > 10) ", and ${skipped.size - 10} more" else ""
    return "$name skipped some mutations, because Komutant does not recognize how `?.`, `?:`, `&&`, or `||` was compiled there: $places$more"
}

internal fun readManifest(file: File): ManifestFile =
    try {
        ManifestFile.Valid(Json.decodeFromString(Files.readString(file.toPath())))
    } catch (error: NoSuchFileException) {
        ManifestFile.Invalid("The mutation manifest file is missing.", error.reportMessage())
    } catch (error: IOException) {
        ManifestFile.Invalid("The mutation manifest file could not be read.", error.reportMessage())
    } catch (error: IllegalArgumentException) {
        ManifestFile.Invalid("The mutation manifest file is invalid.", error.reportMessage())
    }
