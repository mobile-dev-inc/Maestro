# maestro-flow-contract

The flow executor contract: the two interfaces every flow executor implements, and the plain types they carry.

- `FlowExecutor<Device>` has two methods. `readFlow` describes a flow without executing it and needs no device. `execute` executes a flow on a device and returns a `FlowExecutionResult`.
- `FlowListener` receives the five events of an execution: `FlowStarted`, `StepStarted`, `StepFinished`, `OutputWritten` and `FlowFinished`.
- `FailureCodes` and `OutputKinds` are the lists of strings that failures and output files are named by, shared by every executor.

The module depends on nothing else in the repo, and its main code depends only on the Kotlin standard library. The KDoc on each type says what an executor must do with it.

## The event schema

The events and every type they carry are pinned by `src/test/resources/flow-event-schema.golden.txt`. A change to any of them fails `FlowEventSchemaTest` until the golden file is updated and `FLOW_EVENT_SCHEMA_VERSION` is increased.

## The conformance suite

The module's test fixtures hold `FlowExecutorConformanceTest`, an abstract JUnit 5 class with one or more tests per rule of the contract. Each executor runs the suite against itself.

Add the test fixtures to the executor's module:

```kotlin
testImplementation(testFixtures(project(":maestro-flow-contract")))
```

Then subclass the suite and supply a harness: the executor, a fake device, and the executor's own flow text for each scenario.

```kotlin
class MyExecutorConformanceTest : FlowExecutorConformanceTest<MyFakeDevice>() {
    override fun harness() = object : ConformanceHarness<MyFakeDevice> {
        override val executor = MyFlowExecutor()

        override fun device() = MyFakeDevice()

        override fun flow(scenario: ConformanceScenario) = when (scenario) {
            ConformanceScenario.Passes -> oneFile("- first\n- second\n")
            ConformanceScenario.SubflowUsedTwice -> ScenarioFlow(
                files = mapOf("flow.yaml" to "- run: sub.yaml\n- run: sub.yaml\n", "sub.yaml" to "- first\n"),
                main = "flow.yaml",
            )
            else -> TODO("the other four scenarios")
        }
    }

    private fun oneFile(text: String) = ScenarioFlow(files = mapOf("flow.yaml" to text), main = "flow.yaml")
}
```

The suite writes each scenario's files into a temporary workspace and executes the main one. It asserts only on the events the executor sends, the results it returns and what `readFlow` says. It never reads the flow text or the device, so the flow can be written in any format and the fake device can be anything the executor accepts.

### The scenarios

A "top-level command" is a command in the flow's own list of commands, not one in a hook, a loop or a subflow.

| Scenario | The flow |
|---|---|
| `Passes` | At least two top-level commands. Every step passes |
| `SecondStepFails` | At least three top-level commands. The first passes, the second fails and nothing absorbs the failure, the rest do not execute |
| `LoopOfThreePasses` | One loop command with one command inside it, which executes three times. Every step passes |
| `SubflowUsedTwice` | Two top-level commands that each run the same subflow file. The subflow has at least one command. Every step passes |
| `WaitsUntilCancelled` | The first step waits on the fake device for longer than a test would (minutes), so the suite can cancel during it |
| `DoesNotLoad` | A flow the executor cannot load, such as one with a command that does not exist |

Before it checks a rule, the suite checks that the flow did what its scenario asks: the three passing scenarios must end with the verdict `Passed`, `SecondStepFails` with `Failed`, and `readFlow` must throw `InvalidFlowException` for `DoesNotLoad`. A flow that does not is reported with a message that starts with ``Scenario `<name>`:``, which points at the harness and not at the executor.

In `WaitsUntilCancelled` the suite waits up to 30 seconds for the first `StepStarted`, cancels the execution, and waits up to 30 seconds for it to end. An executor that hangs fails the test instead of hanging the build.

### The rules

| Test | What it checks |
|---|---|
| `steps pair up` | Every `StepStarted` is followed by exactly one `StepFinished` with the same step id, in every scenario, including the cancelled one |
| `step ids increase` | The sequence numbers of the step ids increase in the order the steps start |
| `flow finished always fires` | Every execution sends exactly one `FlowFinished`, as its last event. It carries the result `execute` returns |
| `flow finished fires after a cancel` | A cancelled execution ends with a `FlowFinished` whose verdict is `Cancelled` and whose failure is a `Cancelled` |
| `a flow that does not load still finishes` | A flow that does not load sends no `FlowStarted` and one `FlowFinished`. Its verdict is `Failed` and its failure is a `FlowInvalid` with diagnostics |
| `a throwing listener does not change the verdict` | With a listener that throws from every method, `execute` does not throw and the verdict is the same |
| `execute returns a result for a failed execution` | `execute` returns, and does not throw, for a flow whose step fails and for a flow that does not load |
| `execute rethrows a cancellation` | A cancelled `execute` throws the `CancellationException` |
| `command ids match between readFlow and execute` | Every command id on a `StepStarted` is one `readFlow` gives. `readFlow` gives the same ids each time, and each id once |
| `a loop gives one step per pass with the command's id` | The command inside a loop of three passes has three steps, all with its command id |
| `a subflow used twice gives two sets of command ids` | The two uses of one subflow file have different command ids, and the execution reports steps for both |

Step ids must be ones `StepIds` makes, because the suite reads their sequence numbers with `StepIds.sequenceOf`. Command ids can have any form that follows the rules above. `CommandIds` builds ones that do.

### How the suite itself is tested

`ScriptedFlowExecutor`, in this module's tests, is a small executor for a line-based script. It follows the contract, and it can be told to break one rule at a time. `ConformanceSuiteCatchesFaultsTest` runs the suite against each broken version and checks that exactly the tests for the broken rule fail.
