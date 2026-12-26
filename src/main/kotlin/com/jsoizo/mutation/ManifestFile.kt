package com.jsoizo.mutation

import com.jsoizo.mutation.contract.MutationManifest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

internal sealed interface ManifestFile {
    data class Valid(val manifest: MutationManifest) : ManifestFile
    data class Invalid(val summary: String, val cause: String) : ManifestFile
}

internal fun readManifest(file: File): ManifestFile = try {
    ManifestFile.Valid(Json.decodeFromString(Files.readString(file.toPath())))
} catch (error: NoSuchFileException) {
    ManifestFile.Invalid("The mutation manifest file is missing.", error.reportMessage())
} catch (error: IOException) {
    ManifestFile.Invalid("The mutation manifest file could not be read.", error.reportMessage())
} catch (error: SerializationException) {
    ManifestFile.Invalid("The mutation manifest file is invalid.", error.reportMessage())
}
