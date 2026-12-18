package io.github.hhenson.hgl.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessAdapter
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessOutput
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.SystemInfo
import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** A release number such as 2026.12.5 or 0.2.13, compared part by part. */
internal data class HglRelease(val parts: List<Int>) : Comparable<HglRelease> {
    override fun compareTo(other: HglRelease): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val order = parts.getOrElse(i) { 0 }.compareTo(other.parts.getOrElse(i) { 0 })
            if (order != 0) return order
        }
        return 0
    }

    override fun toString() = parts.joinToString(".")

    companion object {
        /** The release [text] names, or null when it is not one or a part does not fit an Int. */
        fun parse(text: String): HglRelease? {
            val match = Regex("""\d+(?:\.\d+)+""").matchEntire(text.trim()) ?: return null
            val parts = match.value.split('.').map { it.toIntOrNull() ?: return null }
            return HglRelease(parts)
        }
    }
}

/** The versions this plugin build was made for (gradle.properties, through the generated resource). */
internal object HglCompatibility {
    private val values = Properties().apply {
        HglCompatibility::class.java.getResourceAsStream("/hgl-compiler.properties")?.use(::load)
    }
    val plugin: String = values.getProperty("plugin", "unknown")
    val minimum: HglRelease = HglRelease.parse(values.getProperty("minimum", "")) ?: HglRelease(listOf(0))
    val tested: HglRelease = HglRelease.parse(values.getProperty("tested", "")) ?: minimum
    val testedHgraph: String = values.getProperty("testedHgraph", "unknown")
    /** The hgl_core revision the plugin's editor support is checked against (spec/hgl_core). */
    val core: String = values.getProperty("core", "unknown")
    /** The hgl_core revision the tested compiler release bundles. */
    val testedCore: String = values.getProperty("testedCore", "unknown")
}

/** What `hgl --version` said, e.g. `hgl 2026.12.5 (hgraph 0.9.36)`. */
internal data class HglCompilerVersion(val path: String, val release: HglRelease?, val hgraph: String?, val reported: String) {
    val described get() = release?.let { "hgl $it" + (hgraph?.let { h -> " (hgraph $h)" } ?: "") } ?: "an unrecognised version"

    /** The hgl_core this compiler bundles, where the plugin knows it: that of the tested release. */
    val core get() = if (release == HglCompatibility.tested) HglCompatibility.testedCore else null

    /** The plugin's and this compiler's hgl_core revisions, or why the compiler's is unknown. */
    fun coreRevisions(): String {
        val plugin = "the plugin's editor support follows hgl_core ${HglCompatibility.core.take(7)}"
        val compiler = core?.let { "$described bundles hgl_core ${it.take(7)}" }
            ?: ("$described does not report the hgl_core it bundles (hgl ${HglCompatibility.tested} bundles " +
                "${HglCompatibility.testedCore.take(7)})")
        return "Core: $plugin; $compiler."
    }

    /**
     * Names a known hgl_core difference between the plugin and this compiler, and what to update; null
     * when they agree or the compiler's revision is unknown. It is independent of the release mismatch.
     */
    fun coreMismatch(): String? {
        val compiler = core ?: return null
        if (compiler == HglCompatibility.core) return null
        return "Core mismatch: ${coreRevisions().removePrefix("Core: ")} The compiler checks programs against " +
            "${compiler.take(7)}; the editor's syntax checks follow ${HglCompatibility.core.take(7)}. Where they disagree, " +
            "the compiler is right. A plugin release that pins hgl_core ${compiler.take(7)} aligns them."
    }

    /** Names the parts and versions that disagree, Core included, and what to update; null when the compiler is the tested release. */
    fun mismatch(): String? = releaseMismatch()?.let { "$it ${coreRevisions()}" }

    private fun releaseMismatch(): String? {
        val tested = "hgl ${HglCompatibility.tested} (hgraph ${HglCompatibility.testedHgraph})"
        val plugin = "HGL plugin ${HglCompatibility.plugin} needs hgl ${HglCompatibility.minimum} or later and was tested with $tested."
        val release = release ?: return "$plugin The configured compiler $path did not report its version " +
            "(hgl --version printed \"${reported.lineSequence().firstOrNull().orEmpty().take(120)}\"). $UPDATE_COMPILER"
        return when {
            release < HglCompatibility.minimum -> "Version mismatch: $plugin The configured compiler $path is $described. $UPDATE_COMPILER"
            release < HglCompatibility.tested -> "Version mismatch: $plugin The configured compiler $path is $described, older than tested. $UPDATE_COMPILER"
            release > HglCompatibility.tested -> "Version mismatch: $plugin The configured compiler $path is $described, newer than tested. " +
                "If this compiler's output is not understood, update the HGL plugin in Settings | Plugins, or use hgl ${HglCompatibility.tested}."
            else -> null
        }
    }

    val isSupported get() = release == null || release >= HglCompatibility.minimum

    companion object {
        private val pattern = Regex("""^hgl\s+(\d+(?:\.\d+)+)(?:\s+\(hgraph\s+([^)\s]+)\))?""", RegexOption.MULTILINE)
        private val cache = ConcurrentHashMap<String, Pair<Long, HglCompilerVersion>>()

        fun parse(path: String, output: String): HglCompilerVersion {
            val match = pattern.find(output)
            return HglCompilerVersion(path, match?.groupValues?.get(1)?.let(HglRelease::parse),
                match?.groupValues?.get(2)?.ifEmpty { null }, output.trim())
        }

        /**
         * Runs `hgl --version` with [command]'s executable and environment. A version that was read is
         * kept for each compiler file; a timeout or failure is asked again next time. The probe is
         * killed, and a ProcessCanceledException thrown, as soon as [cancelled] says so. Throws an
         * [ExecutionException] that says where the IDE looked when the executable is missing.
         */
        fun of(command: GeneralCommandLine, cancelled: () -> Boolean = { false }): HglCompilerVersion {
            val file = locate(command)
            val key = file.path
            val stamp = stampOf(file)
            cache[key]?.takeIf { it.first == stamp }?.let { return it.second }
            val probe = GeneralCommandLine(file.path).withParameters("--version").withWorkDirectory(command.workDirectory)
                .withEnvironment(command.environment).withParentEnvironmentType(command.parentEnvironmentType)
            val output = ProcessOutput()
            val handler = try {
                OSProcessHandler(probe)
            } catch (error: ExecutionException) {
                throw ExecutionException("Cannot start the HGL compiler ${file.path}: ${error.message}", error)
            }
            handler.addProcessListener(CapturingProcessAdapter(output))
            handler.startNotify()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PROBE_TIMEOUT_MS.toLong())
            while (!handler.waitFor(PROBE_POLL_MS)) {
                val stop = cancelled()
                if (stop || System.nanoTime() > deadline) {
                    handler.destroyProcess()
                    handler.waitFor()
                    if (stop) throw ProcessCanceledException()
                    output.setTimeout()
                    break
                }
            }
            val version = if (output.isTimeout) {
                HglCompilerVersion(file.path, null, null, "no answer within ${PROBE_TIMEOUT_MS / 1000} s")
            } else parse(file.path, output.stdout + "\n" + output.stderr)
            if (!output.isTimeout && output.exitCode == 0 && version.release != null) {
                cache[key] = stamp to version
            }
            return version
        }

        private const val PROBE_POLL_MS = 50L

        /** The version already read for [command]'s compiler file, starting no process; null if there is none. */
        fun cached(command: GeneralCommandLine): HglCompilerVersion? {
            val file = runCatching { locate(command) }.getOrNull() ?: return null
            return cache[file.path]?.takeIf { it.first == stampOf(file) }?.second
        }

        private fun stampOf(file: File) = file.lastModified() xor file.length()

        /** The compiler file [command] starts, by the same PATH the process gets. */
        fun locate(command: GeneralCommandLine): File {
            val name = command.exePath
            val environment = command.effectiveEnvironment
            // Windows names its variables in any case, as Path or PATH.
            fun variable(key: String) = environment[key]
                ?: environment.entries.firstOrNull { SystemInfo.isWindows && it.key.equals(key, ignoreCase = true) }?.value
            val path = variable("PATH").orEmpty()
            val given = File(name)
            val file = when {
                given.isAbsolute -> given
                name.contains('/') || name.contains(File.separatorChar) -> File(command.workDirectory ?: File("."), name)
                else -> findInPath(name, path, if (SystemInfo.isWindows) variable("PATHEXT") ?: DEFAULT_PATHEXT else null)
            }
            if (file == null || !file.isFile) {
                val where = if (file == null) "on PATH ($path)" else "at ${file.path}"
                throw ExecutionException("The HGL compiler \"$name\" was not found $where. $INSTALL_COMPILER")
            }
            if (!file.canExecute()) throw ExecutionException("The HGL compiler ${file.path} is not executable. $INSTALL_COMPILER")
            return file
        }

        private const val DEFAULT_PATHEXT = ".COM;.EXE;.BAT;.CMD"

        /**
         * The first executable file named [name] in the [path] directories. With [extensions] (Windows' PATHEXT),
         * a name without one of them is also tried with each, as Windows starts it.
         */
        internal fun findInPath(name: String, path: String, extensions: String?): File? {
            val suffixes = extensions?.split(';')?.map(String::trim)?.filter(String::isNotEmpty)
                ?.takeUnless { list -> list.any { name.endsWith(it, ignoreCase = true) } }
            val separator = if (extensions != null) ';' else File.pathSeparatorChar
            for (directory in path.split(separator).filter(String::isNotBlank)) {
                val candidates = listOf(name) + suffixes.orEmpty().flatMap { listOf(name + it.lowercase(), name + it) }
                // As the OS does, skip a file of that name that cannot be run.
                candidates.map { File(directory, it) }.firstOrNull { it.isFile && it.canExecute() }?.let { return it }
            }
            return null
        }

        internal const val PROBE_TIMEOUT_MS = 15_000
        private val brew get() = if (SystemInfo.isMac || SystemInfo.isLinux) "brew upgrade hhenson/hgraph/hgl" else "the HGL release installer"
        private val UPDATE_COMPILER get() = "Update the compiler ($brew), or set another HGL executable in Settings | Build, Execution, Deployment | HGL."
        private val INSTALL_COMPILER get() = (if (SystemInfo.isMac) "Install it with brew install hhenson/hgraph/hgl, or set" else "Install it, or set") +
            " the HGL executable in Settings | Build, Execution, Deployment | HGL."
    }
}
