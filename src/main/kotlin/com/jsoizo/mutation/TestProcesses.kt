package com.jsoizo.mutation

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.LongByReference
import java.io.File
import java.io.IOException
import java.nio.file.Path

private const val MAX_PROCESS_BYTES = 8 * 1024 * 1024

private data class ProcessLaunch(val arguments: List<String>, val environment: List<String>)

internal fun testProcesses(hits: Path): List<ProcessHandle> {
    val setting = "$HITS_ENV=${hits.toAbsolutePath()}"
    return when {
        Platform.isLinux() -> matchingProcesses(setting) { pid ->
            val directory = File("/proc/$pid")
            ProcessLaunch(linuxEntries(directory.resolve("cmdline")), linuxEntries(directory.resolve("environ")))
        }
        Platform.isMac() -> macTestProcesses(setting)
        else -> emptyList()
    }
}

private fun matchingProcesses(setting: String, launch: (Long) -> ProcessLaunch?): List<ProcessHandle> =
    ProcessHandle.allProcesses().use { processes ->
        processes.filter { process ->
            val fields = launch(process.pid()) ?: return@filter false
            setting in fields.environment ||
                (hasJavaProperty(fields.arguments, "-D$setting") &&
                    process.info().command().orElse("").substringAfterLast('/') == "java")
        }.toList()
    }

private val javaOptionsWithValue = setOf(
    "-cp", "-classpath", "--class-path", "-p", "--module-path", "--upgrade-module-path",
    "--add-modules", "--enable-native-access", "--limit-modules", "--add-reads", "--add-exports",
    "--add-opens", "--patch-module", "--source",
)

private val javaEntryPointOptions = setOf("-jar", "-m", "--module", "--")

private fun hasJavaProperty(arguments: List<String>, property: String): Boolean {
    var index = 1
    while (index < arguments.size) {
        val option = arguments[index]
        if (option == property) return true
        if (!option.startsWith('-') || option in javaEntryPointOptions || option.startsWith("--module=")) return false
        index += if (option in javaOptionsWithValue) 2 else 1
    }
    return false
}

private fun linuxEntries(file: File): List<String> = try {
    // FileInputStream can still read process metadata during interrupt cleanup.
    val bytes = file.inputStream().use { it.readNBytes(MAX_PROCESS_BYTES + 1) }
    if (bytes.size > MAX_PROCESS_BYTES) emptyList() else bytes.decodeToString().split('\u0000')
} catch (_: IOException) {
    emptyList()
}

private const val CTL_KERN = 1
private const val KERN_ARGMAX = 8
private const val KERN_PROCARGS2 = 49

private interface MacSysctl : Library {
    fun sysctl(
        name: IntArray,
        nameLength: Int,
        oldValue: Pointer,
        oldLength: LongByReference,
        newValue: Pointer?,
        newLength: Long,
    ): Int
}

private fun macTestProcesses(setting: String): List<ProcessHandle> = try {
    val sysctl = Native.load(Platform.C_LIBRARY_NAME, MacSysctl::class.java)
    val capacity = Memory(Int.SIZE_BYTES.toLong()).use { limit ->
        val size = LongByReference(limit.size())
        val mib = intArrayOf(CTL_KERN, KERN_ARGMAX)
        if (sysctl.sysctl(mib, mib.size, limit, size, null, 0) != 0 || size.value != limit.size()) {
            throw IOException("Could not read kern.argmax")
        }
        limit.getInt(0)
    }
    if (capacity !in Int.SIZE_BYTES..MAX_PROCESS_BYTES) throw IOException("Invalid kern.argmax: $capacity")
    Memory(capacity.toLong()).use { buffer ->
        matchingProcesses(setting) { pid -> macProcessLaunch(sysctl, buffer, pid.toInt()) }
    }
} catch (error: LinkageError) {
    throw IOException("Could not load sysctl", error)
}

private fun macProcessLaunch(sysctl: MacSysctl, buffer: Memory, pid: Int): ProcessLaunch? {
    val mib = intArrayOf(CTL_KERN, KERN_PROCARGS2, pid)
    val size = LongByReference(buffer.size())
    if (sysctl.sysctl(mib, mib.size, buffer, size, null, 0) != 0 ||
        size.value !in (Int.SIZE_BYTES + 1L)..buffer.size()
    ) return null

    // An argc header and a padded executable path precede argv and the environment.
    val argumentCount = buffer.getInt(0)
    val strings = buffer.getByteArray(Int.SIZE_BYTES.toLong(), size.value.toInt() - Int.SIZE_BYTES).decodeToString()
    val executableEnd = strings.indexOf('\u0000')
    if (executableEnd < 0) return null
    var firstArgument = executableEnd + 1
    while (firstArgument < strings.length && strings[firstArgument] == '\u0000') firstArgument++
    if (argumentCount !in 1..(strings.length - firstArgument)) return null

    val entries = strings.substring(firstArgument).splitToSequence('\u0000').iterator()
    val arguments = List(argumentCount) {
        if (!entries.hasNext()) return null
        entries.next()
    }
    val environment = entries.asSequence().takeWhile { it.isNotEmpty() }.toList()
    return ProcessLaunch(arguments, environment)
}
