package maestro.cli

import maestro.cli.command.runMaestro
import maestro.cli.engine.Engine
import maestro.cli.engine.Engines
import maestro.cli.engine.JvmOptions
import maestro.cli.util.EnvUtils
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

/**
 * The `maestro` command.
 *
 * The client defines the command line and runs every command. What takes no engine it answers alone: help,
 * the version, a command it does not know, and commands such as `login`. For the work on devices and flows
 * it asks an engine, through the engine's API: the Maestro 2 engine that is installed with it, or Maestro 3
 * for flows that are written for it. Whatever the command, the client reports the run to analytics and checks
 * for a newer Maestro.
 */
fun main(args: Array<String>) {
    JvmOptions.takeSystemProperties()
    val maestro2 = try {
        Engine.load(maestro2Dir())
    } catch (e: Engine.NotInstalled) {
        System.err.println(e.message)
        exitProcess(1)
    }
    exitProcess(runMaestro(Engines.installed(maestro2, maestro3Dir()), args))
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

/**
 * Where the Maestro 3 engine is installed, when it is: `engines/maestro-engine-3` in Maestro's folder in the
 * user's home. It is not part of the distribution. `maestro.engine3.dir` names another directory, for running
 * from a build tree.
 */
private fun maestro3Dir(): Path {
    System.getProperty("maestro.engine3.dir")?.let { return Paths.get(it) }
    return EnvUtils.xdgStateHome().resolve("engines").resolve("maestro-engine-3")
}
