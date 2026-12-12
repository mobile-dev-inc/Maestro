package maestro.cli

import maestro.cli.engine.Engine
import maestro.cli.engine.EngineProcess
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

/**
 * The `maestro` command.
 *
 * It has no commands of its own yet: every invocation goes, as it was typed, to the Maestro 2 engine that is
 * installed with it, and the engine's exit code becomes this process's.
 */
fun main(args: Array<String>) {
    val engine = try {
        Engine.load(maestro2Dir())
    } catch (e: Engine.NotInstalled) {
        System.err.println(e.message)
        exitProcess(1)
    }
    exitProcess(EngineProcess(engine).run(args.toList()))
}

/**
 * Where the Maestro 2 engine is installed: `maestro-2` beside this jar, which is `lib/maestro-2` of the
 * distribution. `maestro.engine2.dir` names another directory, for running from a build tree.
 */
private fun maestro2Dir(): Path {
    System.getProperty("maestro.engine2.dir")?.let { return Paths.get(it) }
    val jar = Paths.get(Engine::class.java.protectionDomain.codeSource.location.toURI())
    return jar.resolveSibling("maestro-2")
}
