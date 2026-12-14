package maestro.cli.util

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

/** [raw] trimmed, or null if blank or not printable ASCII (unsafe as a header value). */
internal fun sanitizeGhActionVersion(raw: String?): String? {
    val trimmed = raw?.trim() ?: return null
    if (trimmed.isEmpty()) return null
    return trimmed.takeIf { v -> v.all { it.code in 0x21..0x7E } }
}

object EnvUtils {
    private const val PROD_API_URL = "https://api.copilot.mobile.dev"

    val OS_NAME: String = System.getProperty("os.name")
    val OS_ARCH: String = System.getProperty("os.arch")
    val OS_VERSION: String = System.getProperty("os.version")

    val CLI_VERSION: CliVersion? = getCLIVersion()

    val BASE_API_URL: String
        get() = System.getenv("MAESTRO_API_URL") ?: PROD_API_URL

    /** GitHub Action version for this upload, if set and header-safe. */
    val ghActionVersion: String?
        get() = sanitizeGhActionVersion(System.getenv("MAESTRO_GH_ACTION_VERSION"))

    fun xdgStateHome(): Path {
        if (System.getenv("XDG_STATE_HOME") != null) {
            return Paths.get(System.getenv("XDG_STATE_HOME"), "maestro")
        }

        return Paths.get(System.getProperty("user.home"), ".maestro")
    }

    /** Whether this is a Linux shell on Windows (WSL), where an emulator is not started from. */
    fun isWSL(): Boolean = listOf("WSL_DISTRO_NAME", "IS_WSL").any { !System.getenv(it).isNullOrBlank() }

    /**
     * Returns major version of Java, e.g. 8, 11, 17, 21.
     */
    fun getJavaVersion(): Int {
        // Adapted from https://stackoverflow.com/a/2591122/7009800
        val version = System.getProperty("java.version")
        return if (version.startsWith("1.")) {
            version.substring(2, 3).toInt()
        } else {
            val dot = version.indexOf(".")
            if (dot != -1) version.substring(0, dot).toInt() else 0
        }
    }

    fun getFlutterVersionAndChannel(): Pair<String?, String?> {
        val stdout = try {
             runProcess(
                "flutter",
                "--no-version-check", "--version", "--machine",
            ).joinToString(separator = "")
        } catch (e: IOException) {
            // Flutter is probably not installed
            return Pair(first = null, second = null)
        }

        val mapper = jacksonObjectMapper()
        val version = runCatching {
            val obj: Map<String, String> = mapper.readValue(stdout)
            obj["flutterVersion"].toString()
        }
        val channel = runCatching {
            val obj: Map<String, String> = mapper.readValue(stdout)
            obj["channel"].toString()
        }

        return Pair(first = version.getOrNull(), second = channel.getOrNull())
    }

    /** The version of this distribution, which its build writes into `version.properties`. It is what `maestro --version` prints. */
    fun versionString(): String? {
        val props = try {
            EnvUtils::class.java.classLoader.getResourceAsStream("version.properties").use {
                Properties().apply { load(it) }
            }
        } catch (e: Exception) {
            return null
        }

        return props["version"] as? String
    }

    fun getCLIVersion(): CliVersion? {
        return CliVersion.parse(versionString() ?: return null)
    }
}

internal fun runProcess(program: String, vararg arguments: String): List<String> {
    val process = ProcessBuilder(program, *arguments).start()
    return try {
        process.inputStream.reader().use { it.readLines().map(String::trim) }
    } catch (ignore: Exception) {
        emptyList()
    }
}
