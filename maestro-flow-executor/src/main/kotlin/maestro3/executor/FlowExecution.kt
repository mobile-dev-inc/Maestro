package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.Caps
import maestro.flowexecutor.maestro3.interpreter.Clock
import maestro.flowexecutor.maestro3.interpreter.StepDevice
import maestro.flowexecutor.maestro3.loader.WorkspaceFiles
import maestro.flowexecutor.maestro3.scriptengine.GraalScripts
import maestro.utils.artifacts.ArtifactManifest

/** The interpreter's four interfaces, for one execution. */
internal data class ExecutionPorts(val device: StepDevice, val scripts: Scripts, val clock: Clock, val artifacts: ArtifactSink)

/**
 * One execution of one flow on one device: it loads the flow, executes it through the interpreter, and always
 * ends with a result, a manifest and `FlowFinished`.
 *
 * Its ports are built once, as [ports], the first time they are asked for. Building them opens no file,
 * starts no script engine and cannot throw: whatever can fail happens inside [execute], which turns it into a
 * result. There is one clock, the one in the ports [execute] is given: it stamps every event, and the
 * interpreter reads it.
 *
 * Not built yet: [execute] sends no event and ends `Errored` with "not built".
 *
 * @param listeners the caller's listeners, in the order given.
 * @param clock the clock [ports] holds.
 * @param device the device the flow is executed on.
 */
@Suppress("UnusedPrivateProperty") // Not built yet. The constructor is the class's final one.
internal class FlowExecution(
    private val flowFile: FlowFile,
    private val options: FlowOptions,
    private val listeners: List<FlowListener>,
    clock: Clock,
    device: StepDevice,
) {

    /**
     * The ports of this execution: the device, the script engine, reading a script's uploads through the
     * workspace's files, the clock, and the artifact writer over the output directory.
     */
    val ports: ExecutionPorts by lazy {
        val workspaceFiles = WorkspaceFiles(flowFile.workspaceRoot)
        ExecutionPorts(
            device = device,
            scripts = GraalScripts(options.scriptHttpProxy, device.platform) { scope, reference ->
                workspaceFiles.readBytes(scope.mentioningFile, reference)
            },
            clock = clock,
            // Not built yet: a file is announced to nobody.
            artifacts = ArtifactWriter(options.outputDir) { _, _, _ -> },
        )
    }

    /**
     * Executes the flow through [ports]. It returns the result and throws only to pass on its caller's cancel,
     * after `FlowFinished`.
     */
    @Suppress("UnusedParameter") // Not built yet. The parameters are the function's final ones.
    suspend fun execute(ports: ExecutionPorts = this.ports, caps: Caps = Caps()): FlowExecutionResult =
        FlowExecutionResult(Verdict.Errored, InternalError(FailureCodes.INTERNAL_ERROR, "not built"), ArtifactManifest())
}
