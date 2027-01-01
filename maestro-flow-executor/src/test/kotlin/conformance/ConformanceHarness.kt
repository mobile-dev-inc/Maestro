package maestro.flowexecutor.conformance

import maestro.flowexecutor.contract.FlowExecutor

/**
 * What an executor supplies to run [FlowExecutorConformanceTest] against itself: the executor, a fake device,
 * and its own flow text for each scenario.
 *
 * The suite gives each execution an output directory that exists and is empty. Creating it is the caller's
 * job, so the executor may rely on it being there.
 */
interface ConformanceHarness<Device> {

    /** The executor under test. */
    val executor: FlowExecutor<Device>

    /** A fresh fake device. The suite asks for one per execution and never looks at it. */
    fun device(): Device

    /**
     * This executor's flow for a scenario, in its own flow format. The suite writes the files into a workspace
     * and never reads their text, so the flow only has to do what the scenario's documentation says.
     */
    fun flow(scenario: ConformanceScenario): ScenarioFlow
}

/**
 * The flows the suite executes. Each harness writes each one in its executor's flow format. Two of them need
 * something of the flow format itself: a way to tell a command to carry on after a failure
 * ([CarriesOnAfterAFailure]) and a way to retry a command ([RetryPassesAtSecondAttempt]). An executor without
 * either cannot pass the suite. A "top-level
 * command" is a command in the flow's own list of commands, not one in a hook, a loop or a subflow.
 *
 * A flow may nest deeper than its scenario asks, such as a loop inside the subflow. The suite checks the
 * parent of every step in every scenario, however deep, so deeper flows check more.
 *
 * In the five scenarios where the flow passes, every command that is not inside a loop or a retry must
 * execute exactly once, also the commands of a subflow: the suite expects exactly one step for each. So such
 * a flow has no command that is skipped together with what it holds.
 */
enum class ConformanceScenario {
    /**
     * At least two top-level commands, none of which holds other commands. Every step passes and has no parent.
     * A command may be skipped instead: it still has its one step, which finishes `Skipped`.
     */
    Passes,

    /**
     * At least three top-level commands. The first passes, the second fails and nothing absorbs the failure,
     * and the rest do not execute. The first command may be a retry with a step inside it that finishes `Failed`,
     * as long as the retry passes.
     *
     * The second command must be one that touches the device, such as an assertion or a tap, and must hold no
     * other commands. The executor tries to capture a screenshot when a step fails, so the fake device must be
     * able to take one: the suite expects that screenshot to be announced with the id of a step of that command.
     */
    SecondStepFails,

    /**
     * One top-level command, a loop, with one command inside it, which executes three times. Every step
     * passes. The loop command has exactly one step, and each of the three steps of the command inside it has
     * that step as its parent. `readFlow` gives the command inside as the loop's one
     * subcommand.
     */
    LoopOfThreePasses,

    /**
     * Two top-level commands that each run the same subflow file. The subflow has at least one command. Every
     * step passes. Each of the two commands has exactly one step, and each step of the subflow's commands for
     * that use has that step as its parent. `readFlow` gives each of the two commands the
     * subflow.
     */
    SubflowUsedTwice,

    /**
     * The first step waits on the fake device for longer than a test would, which means minutes. The suite
     * cancels the execution during that step. The suite expects that step to finish `Failed` with a
     * `Cancelled` failure, and no step to start after the cancel.
     */
    WaitsUntilCancelled,

    /** A flow the executor cannot load, such as one with a command that does not exist. */
    DoesNotLoad,

    /**
     * Exactly three top-level commands, none of which holds other commands. The first passes. The second fails
     * and was told to carry on after a failure (in Maestro's flow syntax, a command marked optional). The third
     * passes, and the flow passes.
     *
     * The second command must be one that touches the device, such as an assertion or a tap. Its step finishes
     * `Warned`, and the fake device must be able to take a screenshot: the suite expects one announced with
     * that step's id.
     */
    CarriesOnAfterAFailure,

    /**
     * One top-level command, a retry, with one command inside it. The command inside fails in the first
     * attempt and passes in the second, so the retry and the flow pass. The harness's fake device has to make
     * that happen: for example, an element that is missing the first time it is asked for and there the second.
     *
     * The command inside must be one that touches the device. Its first step finishes `Failed`, and the fake
     * device must be able to take a screenshot: the suite expects one announced with that step's id. `readFlow`
     * gives the command inside as the retry's one subcommand.
     */
    RetryPassesAtSecondAttempt,

    /**
     * At least three top-level commands. The first passes. The second holds exactly one command, which fails:
     * it is a loop (one pass is enough) or a command that runs a subflow file with one command and no hooks.
     * Nothing carries on after the failure, so the second command fails with it, the rest do not execute, and
     * the flow fails.
     *
     * The command inside must be one that touches the device, and the fake device must be able to take a
     * screenshot: the suite expects one announced with the id of that command's step. `readFlow` gives the
     * command inside as the second command's one subcommand, or as the one command of its subflow.
     */
    FailsInsideACommand,
}

/**
 * The files of one scenario's flow.
 *
 * @property files the text of each file, by its path relative to the workspace root, with `/` between
 * segments.
 * @property main the key in [files] of the flow to execute.
 */
class ScenarioFlow(val files: Map<String, String>, val main: String)
