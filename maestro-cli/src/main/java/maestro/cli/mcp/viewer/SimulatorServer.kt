package maestro.cli.mcp.viewer

import maestro.cli.util.Unpacker.binaryDependency
import maestro.cli.util.Unpacker.unpackTree
import java.io.File

/** The `simulator-server` binary, which streams a device's screen to the viewer. It ships inside this jar. */
internal object SimulatorServer {
    private val osName = System.getProperty("os.name").lowercase()
    private val windows = osName.startsWith("windows")
    private val binaryName = if (windows) "simulator-server.exe" else "simulator-server"
    private val binary = binaryDependency(binaryName)

    fun install() {
        // simulator-server expects a sibling `resources/` tree (screen-sharing-agent.jar
        // + per-ABI .so files for physical Android; ffmpeg .so's for linux), so unpack
        // the whole platform subtree rather than just the binary.
        unpackTree(
            classpathPrefix = "deps/simulator-server/${platformDir()}",
            targetDir = binary.parentFile,
            executableEntries = setOf(binaryName),
        )
    }

    fun binary(): File = binary

    private fun platformDir(): String =
        when {
            windows -> "windows"
            osName.contains("mac") || osName.contains("darwin") -> "darwin"
            else -> "linux"
        }
}
