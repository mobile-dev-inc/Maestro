# The Maestro 3 flow executor

`Maestro3FlowExecutor` implements the contract in `../contract/` for flows in the Maestro 3 syntax, on a device-core `Device`. The module's own `AGENTS.md`, at `maestro-flow-executor/AGENTS.md`, covers the contract and the conformance suite. This file covers where things go inside `maestro3/`.

**Do not edit `contract/`.** If the contract is wrong or lacks something, work around it here, as the two stand-ins below do, and raise it with the contract's owners.

## Components

Each folder is a component, and its package is `maestro.flowexecutor.maestro3` plus the folder's name without hyphens. Each row is held by a test in `src/test/kotlin/architecture/ImportRulesTest.kt`, which reads import lines and names written in full. The rules themselves are in `SourceRules.kt` beside it.

| Component | Where | Must not know about | The test that holds it |
|---|---|---|---|
| Flow model and evaluator | `commands/` | The device, control flow, files | `commands know nothing outside the flow model`, `an Expr is read only by the evaluator` |
| Loader | `loader/` | The device, executing scripts | `loader knows nothing of the device or of executing scripts` |
| Interpreter | `interpreter/` | YAML, device-core's `Device` and `Screen`, the filesystem | `interpreter knows nothing of YAML, Device, Screen or the filesystem` |
| Script engine | `script-engine/` | Commands, the device | `script-engine knows nothing of commands or the device` |
| Device adapter | `device-adapter/` | Flows, scripts, scope | `device-adapter knows nothing of flows, scripts or scope` |
| Artifact writer | `executor/ArtifactWriter.kt` | Where the workspace is | `the artifact writer knows nothing of where the workspace is` |
| Shipped listeners | `executor/*Listener.kt` | Control flow | `the shipped listeners know nothing of control flow`, `every listener is in executor, in a file named for one` |
| Wiring | `executor/Maestro3FlowExecutor.kt`, `executor/FlowExecution.kt` | Nothing: it is the one place that sees every component | `executor holds the only wiring` |

The interpreter reaches the outside through four interfaces, declared in `interpreter/Ports.kt` and `commands/Scripts.kt`: the device (`StepDevice`), the script engine (`Scripts`), a clock (`Clock`) and the artifact writer (`ArtifactSink`). `FlowExecution` builds them, once for each execution.

The same test class holds the rules that cut across folders:

- `maestro3 imports nothing from maestro2 or maestro-orchestra`. `maestro-utils` is allowed.
- `maestro3 makes no banned call`: the process environment, system properties, the working directory, `runBlocking`, `Thread.sleep`.
- `maestro3 touches files only through the loader's resolve function and the artifact writer`: `loader/WorkspaceFiles.kt` and `executor/ArtifactWriter.kt`.
- `maestro3 catches only where a failure gets its type`. `SourceRules.CATCH_ALLOWED` lists the files, and what each one turns a throw into.
- `no when over a command, a step, a failure or an outcome has an else`, so the compiler names every place a new one has to be handled.
- `every folder under maestro3 has a rule`. A new folder, or a Kotlin file beside the folders, fails it until `SourceRules.MAESTRO3_FOLDERS` has an entry for it.

Everything here is `internal` except `Maestro3FlowExecutor`, `Clock`, `DevicePlatform` and the factory function `stepTraceListener`. A new declaration is `internal` unless a client of the module has to name it.

## The catalogue comes first

`src/test/kotlin/maestro3/behavior/BEHAVIOURS.md` lists every rule the executor is tested for, with the name of the case that pins it. `CatalogueTest` fails on a test with no row and on a row with no test.

For any change in behaviour, in this order:

1. Add the rule's row to the catalogue, and say where the rule comes from.
2. Write its case and watch it fail. Commit the failing case on its own.
3. Write the code that makes it pass.

A behavior test is a flow as YAML text and a `FakeDevice` in, and the steps and the verdict out (`execute(flow, device)` in `behavior/Harness.kt`). The loader, the evaluator, the interpreter and the script engine are all real in it. Internals get no tests of their own unless they are a pure table.

## Where does this go?

**A new command.** Its catalogue rows and failing cases first: a load case in `LoadTest`, a behavior case, and a `DeviceCoreAdapterTest` case for a new step. Then four places, and the build fails until all four exist:

1. `commands/FlowCommands.kt`: the command as written, in a class named `<Name>Command`, with every field an `Expr` except a file path. For a command that touches the device, also its step in `commands/DeviceSteps.kt`: plain evaluated values, with a name that ends in `Step`.
2. `loader/CommandSpecs.kt`: a `CommandSpec` that declares the command's keys and builds the command, added to `CommandSpecs.all`. Take the name out of `notBuilt` or `unchangedNotBuilt` if it is there.
3. `commands/Evaluate.kt`: the command to its step, in `Evaluator.step`.
4. `device-adapter/DeviceCoreAdapter.kt`: the step to device-core calls, and the answer to a `StepOutcome`.

A fifth place is held by a test and not by the compiler. `CommandFieldsTest`'s case `every command is said to touch the device or never to` fails until the new command's name is in one of two lists: the case's own `onTheDevice`, or `COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE` in `commands/FlowCommands.kt`, which today holds only `runScript`. Evidence capture keeps no screen for a failed step of a command in that set, since the screen says nothing about how such a step ended.

The compiler also asks for a branch in `commands/Describe.kt` (the step's description) and, for a new step, in `device-adapter/Thrown.kt` (the step's name in a failure). A control command (one that holds commands or decides what executes) is different: it has no step and no adapter branch, and it is executed in `interpreter/ExecuteStep.kt`, with branches in `loader/Link.kt` and `loader/FlowInfoMapping.kt`.

The generated checks in `GeneratedCommandChecksTest` find every command class by itself and look up its spec by the class's name: each key accepts `${...}` and goes through the conversion table, and an unknown key is rejected. The catalogue needs a new row for them only when a new family of generated cases is added.

**A new field on a command.** The property on the command class in `FlowCommands.kt`, as an `Expr<T>`. Its key in the command's spec in `CommandSpecs.kt`, using a key class from `loader/Keys.kt`. Its evaluation in `Evaluate.kt`. `CommandFieldsTest` fails on a field that is not an `Expr` and on an `Expr` field with no declared key. A new type of value goes in `commands/ValueTypes.kt`, as one parser that the loader uses for literals and the evaluator uses for script results, with its rows in `ConversionTableTest`. Element defaults are in `commands/Defaults.kt`, and nowhere else.

**A new failure code.** Use one from the contract's `FailureCodes` when it fits. Otherwise add it to `commands/Maestro3FailureCodes.kt`, and say in its comment which failure type carries it. Give the failure its type and code where it happens (the device adapter's `Outcomes.kt` and `Thrown.kt`, the script engine, the evaluator), and don't wrap it again further up. Add the code to the list in the catalogue's preamble.

**A new listener.** One file, `executor/<Name>Listener.kt`, implementing the contract's `FlowListener`, and `StepEvidenceListener` too if it reads a step's evidence. A listener the executor always ships is added to the list `FlowExecution.execute` builds, before the caller's listeners. It is handed what it needs (a way to capture the screen, the `ArtifactSink`) and never the interpreter. The device port has two captures: `StepDevice.captureScreen`, which takes the screenshot and the hierarchy and is what a failed step gets, and `StepDevice.captureScreenshot`, which takes the screenshot and does not read the hierarchy, and is what the contract's one capture option, `captureFullArtifacts`, gets before each step and at the end. That option also asks for a recording of the whole execution, and the contract has device logs captured on every execution with no option. Neither is built here yet: each would be a shipped listener of its own, with its catalogue rows first. Its device calls are capped, with the cap in `interpreter/Caps.kt`. A listener that a client chooses to add, as it does the step trace, is a `private` class behind a public factory function, and the executor does not register it.

**A new line in the Maestro log.** The log is a file of the bundle, which is kept and passed on, so it holds no value the flow evaluated. A step is its id, its command's id and its command's name, and never its description. A failure is its type and its code (`typeAndCode` in `executor/MaestroLogListener.kt`), and never its message or its detail. A problem in a flow that does not load is its file, its line and its code. What a script printed is not written. A file whose name the flow gives has no path on its line: `namedByTheFlow`, in the same file, puts every `ArtifactKind` on one side or the other with no `else`, so a new kind does not compile until it is placed. The log's last line is `Flow ended: ...`, written by `FlowExecution` and not by the listener. It says how the flow ended and nothing of the artifacts, which are finished after the log is written.

**A new time limit.** `interpreter/Caps.kt`, which holds every cap on teardown and on a capture of the screen.

## Deliberately absent

Do not add these. Each was left out on purpose.

- **Sessions.** No state survives between executions. No caller needs it.
- **Pause and resume.** If it is wanted later, it is a listener that waits. Every listener call is awaited.
- **Listeners that steer.** A listener gets plain data and returns nothing. The executor never reads anything from a listener, and a listener that throws is logged and changes nothing. A listener or client that could change a step's outcome or the control flow would make every execution depend on who was listening.
- **Per-command evaluation.** One evaluator and one conversion table serve every command. Code a single command owns must not be able to vary how evaluation, events, failures or paths work. Maestro 2 had a hand-written evaluation function for each command, and they drifted apart.
- **A non-blocking listener mode.** A listener that must not hold up the flow queues on its own side.
- **A second lifecycle concept.** A listener is the one way to take part in an execution's lifecycle. Inside the executor, one function (`executeFlowBody` in `interpreter/ExecuteStep.kt`) executes the top-level flow and every `runFlow` file: `onFlowStart`, the commands, `onFlowComplete`. A hook's commands are ordinary steps. The stages around the top-level flow (building the scope, stopping what was left open, the crash check) are in `interpreter/Lifecycle.kt`.

## Two stand-ins for the contract

Both are here until the contract takes them, and both are `internal` so that nothing outside the module builds on them.

- `interpreter/StepEvidence.kt`: what a step found on the screen, and `StepEvidenceListener`, which is how a listener receives it until `StepFinished` carries it. `StepEvidenceSchemaTest` pins the types with a golden file.
- `commands/Maestro3FailureCodes.kt`: the failure codes the contract's `FailureCodes` does not have yet.

## Running the tests

device-core is not published publicly yet. It resolves from the local Maven repository, and only when Gradle is given the module's init script. From the repository root:

```bash
./gradlew -I maestro-flow-executor/devicecore.init.gradle.kts :maestro-flow-executor:test
./gradlew -I maestro-flow-executor/devicecore.init.gradle.kts :maestro-flow-executor:test --tests '*architecture*'
./gradlew -I maestro-flow-executor/devicecore.init.gradle.kts :maestro-flow-executor:test --tests '*Maestro3ConformanceTest'
./gradlew -I maestro-flow-executor/devicecore.init.gradle.kts :maestro-flow-executor:detekt
```

detekt corrects some findings in place when it fails, so check `git status` after it.
