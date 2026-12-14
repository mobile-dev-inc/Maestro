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
    /** Which engine this is, of those the client knows: [MAESTRO_2] or [MAESTRO_3]. [EngineOnly] marks use these names. */
    val name: String,
    /** The engine's whole classpath, as the `java` command takes it. */
    val classpath: String,
    val mainClass: String,
    /** The JVM options the engine is always started with, ahead of any the user adds. */
    val jvmArgs: List<String>,
) {

    /** What to call this engine when talking to the user. */
    val title: String
        get() = when (name) {
            MAESTRO_2 -> "Maestro 2"
            MAESTRO_3 -> "Maestro 3"
            else -> "the $name engine"
        }

    class NotInstalled(dir: Path) : Exception(
        "This Maestro installation is incomplete: there is no engine in $dir\n" +
            "Install Maestro again: https://docs.maestro.dev/maestro-cli/how-to-install-maestro-cli"
    )

    companion object {
        const val MANIFEST = "engine.properties"

        /** The Maestro 2 engine, which the `maestro-engine-2` module builds and every distribution ships. */
        const val MAESTRO_2 = "maestro-engine-2"

        /** The Maestro 3 engine. It is not part of the distribution: see [Engines]. */
        const val MAESTRO_3 = "maestro-engine-3"

        /** The engine installed in [dir], which the caller knows to be the one called [name]. */
        fun load(dir: Path, name: String = MAESTRO_2): Engine {
            val manifest = dir.resolve(MANIFEST)
            if (!Files.isRegularFile(manifest)) throw NotInstalled(dir)
            val properties = Properties().apply { Files.newInputStream(manifest).use(::load) }
            return Engine(
                name = name,
                // Every jar in the directory. The JVM expands the `*` itself, which keeps the command line short
                // however many jars there are.
                classpath = dir.toString() + File.separator + "*",
                mainClass = properties.getProperty("main-class") ?: throw NotInstalled(dir),
                jvmArgs = properties.getProperty("jvm-args").orEmpty().split(' ').filter { it.isNotEmpty() },
            )
        }
    }
}
