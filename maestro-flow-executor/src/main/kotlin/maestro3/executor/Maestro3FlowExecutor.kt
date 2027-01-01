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
import maestro.flowexecutor.maestro3.commands.appIdAsWritten
import maestro.flowexecutor.maestro3.commands.describeAsWritten
import maestro.flowexecutor.maestro3.deviceadapter.DeviceCoreAdapter
import maestro.flowexecutor.maestro3.interpreter.Clock
import maestro.flowexecutor.maestro3.loader.LoadResult
import maestro.flowexecutor.maestro3.loader.Loader
import maestro.flowexecutor.maestro3.loader.flowInfo
import maestro.flowexecutor.maestro3.scriptengine.GraalScripts
import java.time.Instant

/**
 * The Maestro 3 flow executor: it executes a flow in the Maestro 3 syntax on a device-core device.
 *
 * @param clock the time every event is stamped with.
 * @param platformOf the platform of a device. A device-core device does not say, so whoever connects it does.
 */
class Maestro3FlowExecutor(
    private val clock: Clock = Clock { Instant.now() },
    private val platformOf: (Device) -> DevicePlatform? = { null },
) : FlowExecutor<Device> {

    /**
     * Every script in the flow is checked to be JavaScript and none is evaluated. The script engine that checks
     * them is made for this call and closed with it: it is given no proxy, no platform and no file to read.
     */
    override fun readFlow(flowFile: FlowFile): FlowInfo =
        GraalScripts(proxy = null, platform = null) { _, _ -> null }.use { syntax ->
            when (val loaded = Loader(syntax).load(flowFile)) {
                is LoadResult.Invalid -> throw InvalidFlowException(loaded.diagnostics)
                is LoadResult.Loaded -> flowInfo(loaded.flow, ::describeAsWritten, ::appIdAsWritten)
            }
        }

    override suspend fun execute(
        flowFile: FlowFile,
        device: Device,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult =
        FlowExecution(flowFile, options, listeners, clock, DeviceCoreAdapter(device, platformOf(device))).execute()
}
