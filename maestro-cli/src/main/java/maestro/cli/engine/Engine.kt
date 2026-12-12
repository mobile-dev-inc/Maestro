package maestro.cli.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * A Maestro engine as it is installed: a directory of jars, and how to start a JVM on them.
 *
 * The directory holds `engine.properties`, written by the engine's own build, so the client carries no
 * knowledge of an engine beyond where it is.
 */
internal class Engine(
    /** The engine's whole classpath, as the `java` command takes it. */
    val classpath: String,
    val mainClass: String,
    /** The JVM options the engine is always started with, ahead of any the user adds. */
    val jvmArgs: List<String>,
    /** The main class that serves the engine's API, for the commands the client runs itself. See [EngineApi]. */
    val apiMainClass: String? = null,
) {

    class NotInstalled(dir: Path) : Exception(
        "This Maestro installation is incomplete: there is no engine in $dir\n" +
            "Install Maestro again: https://docs.maestro.dev/maestro-cli/how-to-install-maestro-cli"
    )

    companion object {
        const val MANIFEST = "engine.properties"

        fun load(dir: Path): Engine {
            val manifest = dir.resolve(MANIFEST)
            if (!Files.isRegularFile(manifest)) throw NotInstalled(dir)
            val properties = Properties().apply { Files.newInputStream(manifest).use(::load) }
            return Engine(
                // Every jar in the directory. The JVM expands the `*` itself, which keeps the command line short
                // however many jars there are.
                classpath = dir.toString() + File.separator + "*",
                mainClass = properties.getProperty("main-class") ?: throw NotInstalled(dir),
                jvmArgs = properties.getProperty("jvm-args").orEmpty().split(' ').filter { it.isNotEmpty() },
                apiMainClass = properties.getProperty("api-main-class"),
            )
        }
    }
}
