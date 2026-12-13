package maestro.cli

import maestro.cli.command.runMaestro
import maestro.cli.engine.Engine
import maestro.cli.engine.JvmOptions
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

/**
 * The `maestro` command.
 *
 * The client defines the command line, and answers what takes no engine: help, the version, a command it does
 * not know, and commands such as `login`. It runs `mcp` and a suite of flows itself, asking the engine for the
 * work on devices. Every other command goes, as it was typed, to the Maestro 2 engine that is installed with
 * it, and the engine's exit code becomes this process's. Whichever it is, the client reports the run to analytics and checks for a newer Maestro.
 */
fun main(args: Array<String>) {
    JvmOptions.takeSystemProperties()
    val engine = try {
        Engine.load(maestro2Dir())
    } catch (e: Engine.NotInstalled) {
        System.err.println(e.message)
        exitProcess(1)
    }
    exitProcess(runMaestro(engine, args))
}

/**
 * Where the Maestro 2 engine is installed: `maestro-engine-2` beside this jar, which is `lib/maestro-engine-2` of the
 * distribution. `maestro.engine2.dir` names another directory, for running from a build tree.
 */
private fun maestro2Dir(): Path {
    System.getProperty("maestro.engine2.dir")?.let { return Paths.get(it) }
    val jar = Paths.get(Engine::class.java.protectionDomain.codeSource.location.toURI())
    return jar.resolveSibling("maestro-engine-2")
}
