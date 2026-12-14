package maestro.cli.engine

import maestro.cli.CliError
import java.io.File

/**
 * The engines of a session that lasts, such as an MCP server's: Maestro 2, and Maestro 3 where it is installed.
 *
 * Each engine's process is started by the first request to it and kept, with its devices, until the session
 * ends.
 */
internal class EngineApis(
    val maestro2: EngineApi,
    /** Null when Maestro 3 is not installed. */
    val maestro3: EngineApi? = null,
    /** What to tell the user when Maestro 3 is needed and missing, given what needs it. */
    private val notInstalled: (neededFor: String) -> String = { "$it, and Maestro 3 is not installed." },
) : AutoCloseable {

    /** An API for each engine of [engines] that is installed, made by [api]. */
    constructor(engines: Engines, api: (Engine) -> EngineApi) :
        this(api(engines.maestro2), engines.maestro3?.let(api), engines::notInstalled)

    /** Maestro 3. Throws [CliError] when it is not installed; [neededFor] says what needs it. */
    fun maestro3(neededFor: String): EngineApi = maestro3 ?: throw CliError(notInstalled(neededFor))

    /**
     * The engine that runs [flows], each a flow file or a folder of them: see [WorkspaceVersion]. Throws
     * [CliError] when the flows are of different versions, or are for Maestro 3 and it is not installed.
     */
    fun forFlows(flows: Collection<File>, config: File? = null): EngineApi {
        val found = WorkspaceVersion.of(flows, config)
        return if (found.version == 3) maestro3(Engines.writtenForMaestro3(found)) else maestro2
    }

    override fun close() {
        maestro2.close()
        maestro3?.close()
    }
}
