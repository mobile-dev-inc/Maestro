package maestro.cli.engine

import maestro.cli.CliError
import java.io.File
import java.nio.file.Path

/**
 * The engines this client can use: Maestro 2, which every distribution ships, and Maestro 3 where it is
 * installed.
 *
 * Flows decide which engine runs them: see [WorkspaceVersion]. A command that takes no flows uses Maestro 2,
 * unless it is named for Maestro 3, as `hierarchy3` is.
 */
internal class Engines(
    val maestro2: Engine,
    /** Looks for Maestro 3 and returns null when it is not installed. Called once, the first time it is needed. */
    findMaestro3: () -> Engine?,
    /** Where Maestro 3 is looked for, to tell the user when it is missing. */
    private val maestro3Dir: Path? = null,
) {

    /** Engines that are already loaded. With no [maestro3], Maestro 3 counts as not installed. */
    constructor(maestro2: Engine, maestro3: Engine? = null) : this(maestro2, { maestro3 })

    /** Maestro 3, or null when it is not installed. */
    val maestro3: Engine? by lazy(findMaestro3)

    /**
     * Maestro 3. Throws [CliError] when it is not installed. [neededFor] starts the message with what needs
     * it, as a sentence without its full stop.
     */
    fun maestro3(neededFor: String): Engine = maestro3 ?: throw CliError(notInstalled(neededFor))

    /**
     * The engine that runs [flows], each a flow file or a folder of them. [config] is the `--config` file.
     *
     * Throws [CliError] when the flows are of different versions, or are for Maestro 3 and it is not installed.
     */
    fun forFlows(flows: Collection<File>, config: File? = null): Engine {
        val found = WorkspaceVersion.of(flows, config)
        if (found.version != 3) return maestro2
        return maestro3(writtenForMaestro3(found))
    }

    /** What to tell the user when Maestro 3 is needed and missing. */
    fun notInstalled(neededFor: String): String =
        "$neededFor, and Maestro 3 is not installed." + (maestro3Dir?.let { "\nMaestro looks for it in $it" } ?: "")

    companion object {
        /** Why Maestro 3 is needed for flows whose version was [found] to be 3. */
        fun writtenForMaestro3(found: WorkspaceVersion.Found): String =
            "These flows are written for Maestro 3 (`version: 3` in ${found.config})"

        /** Maestro 2 as loaded, and Maestro 3 if it is installed in [maestro3Dir]. */
        fun installed(maestro2: Engine, maestro3Dir: Path): Engines = Engines(
            maestro2 = maestro2,
            findMaestro3 = {
                try {
                    Engine.load(maestro3Dir, Engine.MAESTRO_3)
                } catch (e: Engine.NotInstalled) {
                    null
                }
            },
            maestro3Dir = maestro3Dir,
        )
    }
}
