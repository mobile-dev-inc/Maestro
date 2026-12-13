package maestro.cli.engine

import sun.misc.Signal
import sun.misc.SignalHandler
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Starts an engine as a child JVM, in the same directory and environment as this process.
 *
 * [run] gives it this process's place at the terminal: it reads and writes the same stdin, stdout and stderr,
 * and its exit code is handed back. [startApi] keeps its stdin and stdout for talking to it. See [EngineApi].
 */
internal class EngineProcess(
    private val engine: Engine,
    private val environment: Map<String, String> = System.getenv(),
    private val windows: Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true),
    /** The engine runs on the JVM the start script chose for the client, and checked the version of. */
    private val javaHome: Path = Paths.get(System.getProperty("java.home")),
) {

    fun command(
        arguments: List<String>,
        mainClass: String = engine.mainClass,
        properties: Map<String, String> = emptyMap(),
    ): List<String> {
        val java = javaHome.resolve("bin").resolve(if (windows) "java.exe" else "java").toString()
        val rest = engine.jvmArgs +
            JvmOptions.fromEnvironment(environment, windows) +
            properties.map { (name, value) -> "-D$name=$value" } +
            listOf("-classpath", engine.classpath, mainClass) +
            arguments
        return listOf(java) + if (windows) rest.map(WindowsArguments::quote) else rest
    }

    /**
     * Runs the engine and returns its exit code. It does not return once this process has been told to stop:
     * then the run was cut short, and this process ends with the engine, with nothing more to do or to say.
     *
     * [properties] are system properties for the engine's JVM, which is how the client tells an engine what
     * is not on the command line the user typed.
     */
    fun run(arguments: List<String>, properties: Map<String, String> = emptyMap()): Int {
        val process = ProcessBuilder(command(arguments, properties = properties)).inheritIO().start()
        Runtime.getRuntime().addShutdownHook(Thread({ stop(process) }, "stop-engine"))
        if (!windows) dieOfInterrupt(after = { stop(process) })
        val exitCode = process.waitFor()
        while (stopping) Thread.sleep(Long.MAX_VALUE)
        return exitCode
    }

    /**
     * Starts the engine's API. What the engine prints for a person to read still goes to this process's stderr.
     *
     * [logs] is a folder for the engine to keep its log in, and [verbose] has it print the log as well.
     */
    fun startApi(logs: Path? = null, verbose: Boolean = false): Process =
        ProcessBuilder(apiCommand(logs, verbose))
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()

    fun apiCommand(logs: Path? = null, verbose: Boolean = false): List<String> {
        val mainClass = engine.apiMainClass ?: throw IOException("its engine.properties names no api-main-class")
        val arguments = listOfNotNull("--logs".takeIf { logs != null }, logs?.toAbsolutePath()?.toString(), "--verbose".takeIf { verbose })
        return command(arguments, mainClass)
    }

    @Volatile
    private var stopping = false

    /**
     * Has an interrupt, which is what a Ctrl-C sends, end this process as it ends a program that does not handle
     * it: killed by the signal, once [after] has run.
     *
     * Left to the JVM, the process would exit with a status of its own. A shell takes that for a program that
     * dealt with the interrupt itself, and carries on: with the next round of a loop, where the user meant to
     * stop the loop.
     */
    private fun dieOfInterrupt(after: () -> Unit) {
        // A JVM that was told to leave signals alone (-Xrs) refuses the handler. It then ends as JVMs do.
        runCatching {
            Signal.handle(Signal("INT")) { interrupt ->
                after()
                // Now without a handler, the interrupt is sent again. The JVM only raises signals it handles.
                Signal.handle(interrupt, SignalHandler.SIG_DFL)
                ProcessBuilder("kill", "-INT", ProcessHandle.current().pid().toString()).start().waitFor()
                // Not reached, unless there was no sending it. Then the exit is the one the JVM would have made.
                Runtime.getRuntime().halt(128 + interrupt.number)
            }
        }
    }

    /**
     * Runs when this process is told to stop while the engine is still going.
     *
     * A Ctrl-C needs no passing on: the terminal sends it to both processes. A signal sent to this process
     * alone does, or the engine would run on with nothing in front of it. Either way this process stays until
     * the engine has finished shutting down, so that whoever started `maestro` does not get control back while
     * the engine is still closing its session and writing its last output.
     */
    private fun stop(process: Process) {
        stopping = true
        if (!process.isAlive) return
        // On Windows destroy() does not ask, it kills, and the engine would lose its own shutdown. What stops a
        // console process there is a console event, and the engine has had the same one.
        if (!windows) process.destroy()
        process.waitFor()
    }
}
