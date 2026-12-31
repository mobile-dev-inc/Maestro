package maestro.flowexecutor.conformance

import maestro.flowexecutor.contract.FlowExecutor

/**
 * What an executor supplies to run [FlowExecutorConformanceTest] against itself: the executor, a fake device,
 * and its own flow text for each scenario.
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
 * The flows the suite executes. Each harness writes each one in its executor's flow format. A "top-level
 * command" is a command in the flow's own list of commands, not one in a hook, a loop or a subflow.
 */
enum class ConformanceScenario {
    /** At least two top-level commands. Every step passes. */
    Passes,

    /**
     * At least three top-level commands. The first passes, the second fails and nothing absorbs the failure,
     * and the rest do not execute.
     */
    SecondStepFails,

    /** One loop command with one command inside it, which executes three times. Every step passes. */
    LoopOfThreePasses,

    /**
     * Two top-level commands that each run the same subflow file. The subflow has at least one command. Every
     * step passes.
     */
    SubflowUsedTwice,

    /**
     * The first step waits on the fake device for longer than a test would, which means minutes. The suite
     * cancels the execution during that step.
     */
    WaitsUntilCancelled,

    /** A flow the executor cannot load, such as one with a command that does not exist. */
    DoesNotLoad,
}

/**
 * The files of one scenario's flow.
 *
 * @property files the text of each file, by its path relative to the workspace root, with `/` between
 * segments.
 * @property main the key in [files] of the flow to execute.
 */
class ScenarioFlow(val files: Map<String, String>, val main: String)
