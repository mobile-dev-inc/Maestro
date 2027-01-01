# The Maestro 3 flow executor

`Maestro3FlowExecutor` implements the contract in `../contract/` for flows in the Maestro 3 syntax, on a device-core `Device`. The module's own `AGENTS.md` covers the contract and the conformance suite. This file covers where things go inside `maestro3/`.

## Components

Each row is held by a test in `src/test/kotlin/architecture/ImportRulesTest.kt`, with the rules in `SourceRules.kt` beside it.

| Component | Where | Must not know about | The test that holds it |
|---|---|---|---|
| Flow model and evaluator | `commands/` | The device, control flow, files | `commands know nothing outside the flow model`, `an Expr is read only by the evaluator` |
| Loader | `loader/` | The device, executing scripts | `loader knows nothing of the device or of executing scripts` |
| Interpreter | `interpreter/` | YAML, device-core's `Device` and `Screen`, the filesystem | `interpreter knows nothing of YAML, Device, Screen or the filesystem` |
| Script engine | `script-engine/` | Commands, the device | `script-engine knows nothing of commands or the device` |
| Device adapter | `device-adapter/` | Flows, scripts, scope | `device-adapter knows nothing of flows, scripts or scope` |
| Artifact writer | `executor/ArtifactWriter.kt` | Where the workspace is | `the artifact writer knows nothing of where the workspace is` |
| Shipped listeners | `executor/*Listener.kt` | Control flow | `the shipped listeners know nothing of control flow`, `every listener is in executor, in a file named for one` |
| Wiring | The rest of `executor/` | Nothing: it alone sees every component | `executor holds the only wiring` |

The same test class holds the rules that cut across folders. Two of them a change often meets:

- `maestro3 catches only where a failure gets its type`. `SourceRules.CATCH_ALLOWED` lists the files and the two folders that may catch.
- `no when over a command, a step, a failure or an outcome has an else`, so the compiler names every place a new one has to be handled.

Everything here is `internal` except `Maestro3FlowExecutor`, `Clock`, `DevicePlatform` and the factory function `stepTraceListener`.

## Running the tests

device-core is not published, so every Gradle command for this module needs the init script `maestro-flow-executor/devicecore.init.gradle.kts`, passed with `-I` from the repository root:

```bash
./gradlew -I maestro-flow-executor/devicecore.init.gradle.kts :maestro-flow-executor:test
./gradlew -I maestro-flow-executor/devicecore.init.gradle.kts :maestro-flow-executor:detekt
```

Without the init script the module does not resolve.

## Where does this go?

Every change of behaviour starts with its row in `src/test/kotlin/maestro3/behavior/BEHAVIOURS.md` and its failing case. `CatalogueTest` fails on a test with no row and on a row with no test.

A behavior case is a flow as YAML text and a `FakeDevice` in, and the steps and the verdict out (`execute(flow, device)` in `behavior/Harness.kt`). Code behind it has cases of its own in five places: load cases, a device adapter case for each step, pure tables, file access, and the script engine, whose JS API, stop and close are tested directly.

**A new command.** Four places, and the compiler or a test names each one that is missing:

1. `commands/FlowCommands.kt`: the command as written, in a class named `<Name>Command`, with every field an `Expr` except a file. For a command that touches the device, also its step in `commands/DeviceSteps.kt`.
2. `loader/CommandSpecs.kt`: a `CommandSpec` with the command's keys, added to `CommandSpecs.all`, and the name taken out of `notBuilt` or `unchangedNotBuilt`.
3. `commands/Evaluate.kt`: the command to its step, in `Evaluator.step`.
4. `device-adapter/DeviceCoreAdapter.kt`: the step to device-core calls, and the answer to a `StepOutcome`.

The compiler also asks for a branch in `commands/Describe.kt` (the step's description) and, for a new step, in `device-adapter/Thrown.kt` (whether a failed operation during the step is the flow's fault or the device being unavailable).

`CommandFieldsTest`'s case `every command is said to touch the device or never to` fails until the new command's name is in the case's own `onTheDevice`, or in `COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE` in `commands/FlowCommands.kt` and in what the case expects of that set.

A control command (one that holds commands or decides what executes) has no step and no adapter branch. It is executed in `interpreter/ExecuteStep.kt`, with branches in `loader/Link.kt` and `loader/FlowInfoMapping.kt`.

**A new field on a command.** The property on the command class in `FlowCommands.kt`, as an `Expr<T>`. Its key in the command's spec in `CommandSpecs.kt`, using a key class from `loader/Keys.kt`. Its evaluation in `Evaluate.kt`.

**A new failure code.** Use one from the contract's `FailureCodes` when it fits. Otherwise add it to `commands/Maestro3FailureCodes.kt`, and say in its comment which failure type carries it. Give the failure its type and code where it happens (the device adapter's `Outcomes.kt` and `Thrown.kt`, the script engine, the evaluator), and don't wrap it again further up. Add the code to the list in the catalogue's preamble and to the golden file that `StepEvidenceSchemaTest` reads.

**A new listener.** One file, `executor/<Name>Listener.kt`, implementing the contract's `FlowListener`, and `StepEvidenceListener` too if it reads a step's evidence. A listener the executor always ships is added to the list `FlowExecution.execute` builds, before the caller's listeners. A listener that a client chooses to add, as it does the step trace, is a `private` class behind a public factory function.

A shipped listener that needs the screen is handed one of the two captures of `StepDevice` (`interpreter/Ports.kt`), with its cap from `interpreter/Caps.kt`. `captureScreen` takes the screenshot and the hierarchy, and is what a failed step gets. `captureScreenshot` takes the screenshot alone, and is what `captureFullArtifacts` gets before each step and at the end of the flow.

**A new line in the Maestro log.** The log is a file of the bundle, which is kept and passed on, so it holds no value the flow evaluated. A step is its id, its command's id and its command's name, and never its description. A failure is its type and its code (`typeAndCode` in `executor/MaestroLogListener.kt`), and never its message or its detail. The reason a step was skipped is written as it is, so a reason is a fixed sentence. A file whose name the flow gives has no path on its line (`namedByTheFlow`, in the same file).

## Deliberately absent

Each of these was left out on purpose.

- **Sessions.** No state survives between executions. No caller needs it.
- **Pause and resume.** If it is wanted later, it is a listener that waits. Every listener call is awaited.
- **Listeners that steer.** A listener gets plain data and returns nothing. One that throws is logged and changes nothing. A listener that could change a step's outcome would make every execution depend on who was listening.
- **Per-command evaluation.** One evaluator and one conversion table serve every command. Maestro 2 had a hand-written evaluation function for each command, and they drifted apart.
- **A non-blocking listener mode.** A listener that must not hold up the flow queues on its own side.
- **A second lifecycle concept.** A listener is the one way to take part in an execution's lifecycle. One function (`executeFlowBody` in `interpreter/ExecuteStep.kt`) executes the top-level flow and every `runFlow` file, and a hook's commands are ordinary steps.
