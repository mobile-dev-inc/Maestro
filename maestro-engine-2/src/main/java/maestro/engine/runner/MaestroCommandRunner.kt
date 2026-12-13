/*
 *
 *  Copyright (c) 2022 mobile.dev inc.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 *
 */

package maestro.engine.runner

import maestro.Maestro
import maestro.MaestroException
import maestro.engine.report.SingleScreenFlowAIOutput
import maestro.engine.report.FlowAIOutput
import maestro.orchestra.MaestroCommand
import maestro.orchestra.Orchestra
import maestro.orchestra.debug.CommandDebugMetadata
import maestro.orchestra.debug.CommandStatus
import maestro.orchestra.debug.FlowDebugOutput
import maestro.utils.CliInsights
import org.slf4j.LoggerFactory
import maestro.engine.util.ScreenshotUtils
import java.nio.file.Path

/** Is told what happens to each command of a run, as it happens. */
interface CommandListener {
    /** [command] is now [status]. [error] is what failed it. */
    fun onStatus(command: MaestroCommand, status: CommandStatus, error: Throwable? = null)

    /** More is known about [command]: how it reads once its scripts are evaluated, what it logged. */
    fun onMetadata(command: MaestroCommand, metadata: Orchestra.CommandMetadata)
}

/**
 * Runs a list of Maestro commands, and tells a listener what happens to each.
 *
 * Should not know what a "flow" is.
 */
object MaestroCommandRunner {

    private val logger = LoggerFactory.getLogger(MaestroCommandRunner::class.java)

    suspend fun runCommands(
        maestro: Maestro,
        commands: List<MaestroCommand>,
        debugOutput: FlowDebugOutput,
        aiOutput: FlowAIOutput,
        apiKey: String? = null,
        analyze: Boolean = false,
        artifactsDir: Path? = null,
        listener: CommandListener? = null,
        /**
         * Whether the log gets what is known of a command once its scripts are evaluated. That holds what the
         * flow was given, secrets too, which the log of a suite has never held.
         */
        logMetadata: Boolean = true,
    ): Orchestra.FlowResult {
        var commandSequenceNumber = 0

        val orchestra = Orchestra(
            maestro = maestro,
            artifactsDir = artifactsDir,
            // --analyze feeds the AI from the bundle: capture a per-step screenshot
            // for every command so the analysis has the full visual trail.
            captureFullArtifacts = analyze,
            insights = CliInsights,
            onCommandStart = { _, command ->
                logger.info("${command.description()} RUNNING")
                debugOutput.commands[command] = CommandDebugMetadata(
                    timestamp = System.currentTimeMillis(),
                    status = CommandStatus.RUNNING,
                    sequenceNumber = commandSequenceNumber++
                )
                listener?.onStatus(command, CommandStatus.RUNNING)
            },
            onCommandComplete = { _, command ->
                logger.info("${command.description()} COMPLETED")
                debugOutput.commands[command]?.apply {
                    status = CommandStatus.COMPLETED
                    calculateDuration()
                }
                listener?.onStatus(command, CommandStatus.COMPLETED)
            },
            onCommandFailed = { _, command, e ->
                debugOutput.commands[command]?.apply {
                    status = CommandStatus.FAILED
                    calculateDuration()
                    error = e
                }

                if (e !is MaestroException) {
                    throw e
                } else {
                    debugOutput.exception = e
                }

                logger.info("${command.description()} FAILED")
                listener?.onStatus(command, CommandStatus.FAILED, e)
                Orchestra.ErrorResolution.FAIL
            },
            onCommandSkipped = { _, command ->
                logger.info("${command.description()} SKIPPED")
                debugOutput.commands[command]?.apply {
                    status = CommandStatus.SKIPPED
                }
                listener?.onStatus(command, CommandStatus.SKIPPED)
            },
            onCommandWarned = { _, command ->
                logger.info("${command.description()} WARNED")
                debugOutput.commands[command]?.apply {
                    status = CommandStatus.WARNED
                }
                listener?.onStatus(command, CommandStatus.WARNED)
            },
            onCommandReset = { command ->
                logger.info("${command.description()} PENDING")
                debugOutput.commands[command]?.apply {
                    status = CommandStatus.PENDING
                }
                listener?.onStatus(command, CommandStatus.PENDING)
            },
            onCommandMetadataUpdate = { command, metadata ->
                if (logMetadata) logger.info("${command.description()} metadata $metadata")
                // Update debug output with evaluated command for interpolated labels
                debugOutput.commands[command]?.evaluatedCommand = metadata.evaluatedCommand
                listener?.onMetadata(command, metadata)
            },
            onCommandGeneratedOutput = { command, defects, screenshot ->
                logger.info("${command.description()} generated output")
                val screenshotPath = ScreenshotUtils.writeAIscreenshot(screenshot)
                aiOutput.screenOutputs.add(
                    SingleScreenFlowAIOutput(
                        screenshotPath = screenshotPath,
                        defects = defects,
                    )
                )
            },
            apiKey = apiKey,    
        )

        return orchestra.runFlow(commands)
    }
}
