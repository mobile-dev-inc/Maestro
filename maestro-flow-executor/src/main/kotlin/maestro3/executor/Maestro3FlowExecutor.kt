package maestro.flowexecutor.maestro3.executor

import dev.mobile.devicecore.prototype.api.Device
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.ScriptSyntax
import maestro.flowexecutor.maestro3.deviceadapter.DeviceCoreAdapter
import maestro.flowexecutor.maestro3.interpreter.Clock
import maestro.flowexecutor.maestro3.loader.LoadResult
import maestro.flowexecutor.maestro3.loader.Loader
import java.time.Instant

/**
 * The Maestro 3 flow executor: it executes a flow in the Maestro 3 syntax on a device-core device.
 *
 * Not built yet: every execution ends `Errored` with "not built" and sends no event.
 *
 * @param clock the time every event is stamped with.
 * @param platformOf the platform of a device. A device-core device does not say, so whoever connects it does.
 */
class Maestro3FlowExecutor(
    private val clock: Clock = Clock { Instant.now() },
    private val platformOf: (Device) -> DevicePlatform? = { null },
) : FlowExecutor<Device> {

    /** Not built yet: a flow that loads is reported with its name and tags as written and with no commands. */
    override fun readFlow(flowFile: FlowFile): FlowInfo =
        when (val loaded = Loader(ScriptSyntax { null }).load(flowFile)) {
            is LoadResult.Invalid -> throw InvalidFlowException(loaded.diagnostics)
            is LoadResult.Loaded -> FlowInfo(
                name = loaded.flow.flow.header.name.orEmpty(),
                tags = loaded.flow.flow.header.tags,
                appId = null,
                properties = emptyMap(),
                files = emptyList(),
                warnings = loaded.flow.warnings,
                onFlowStart = emptyList(),
                commands = emptyList(),
                onFlowComplete = emptyList(),
            )
        }

    override suspend fun execute(
        flowFile: FlowFile,
        device: Device,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult =
        FlowExecution(flowFile, options, listeners, clock, DeviceCoreAdapter(device, platformOf(device))).execute()
}
