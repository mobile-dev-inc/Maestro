package maestro.flowexecutor.maestro3.executor

import dev.mobile.devicecore.prototype.api.Device
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.deviceadapter.DeviceCoreAdapter
import maestro.flowexecutor.maestro3.interpreter.Clock
import java.time.Instant

/**
 * The Maestro 3 flow executor: it executes a flow in the Maestro 3 syntax on a device-core device.
 *
 * Not built yet: no flow loads, and every execution ends `Errored` with "not built" and sends no event.
 *
 * @param clock the time every event is stamped with.
 * @param platformOf the platform of a device. A device-core device does not say, so whoever connects it does.
 */
class Maestro3FlowExecutor(
    private val clock: Clock = Clock { Instant.now() },
    private val platformOf: (Device) -> DevicePlatform? = { null },
) : FlowExecutor<Device> {

    override fun readFlow(flowFile: FlowFile): FlowInfo =
        throw InvalidFlowException(listOf(Diagnostic("not_built", "not built", flowFile.path, 1, null)))

    override suspend fun execute(
        flowFile: FlowFile,
        device: Device,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult {
        val execution = FlowExecution(flowFile, options, listeners, clock)
        return execution.execute(execution.ports(DeviceCoreAdapter(device, platformOf(device))))
    }
}
