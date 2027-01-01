# maestro-flow-executor

Flow executors and the contract they implement. The module holds the contract and one executor, the Maestro 2 executor, which puts the existing YAML parser and `Orchestra` behind the contract. A second executor will implement the same contract, in its own package. `maestro-cli` runs every local flow with the Maestro 2 executor: `maestro test` and the MCP server's `run` tool through `maestro-flow-runner`, and `maestro record` directly.

## Layout

The module's root package is `maestro.flowexecutor`. Folders leave that prefix out, so `src/main/kotlin/contract/` holds the package `maestro.flowexecutor.contract`.

| Folder | What it holds |
|---|---|
| `src/main/kotlin/contract/` | The contract: `FlowExecutor`, `FlowListener`, the types and events they carry (`ArtifactWritten` among them), and `FailureCodes` |
| `src/main/kotlin/maestro2/` | The Maestro 2 executor: `Maestro2FlowExecutor` and what it is made of. See "The Maestro 2 executor" below |
| `src/test/kotlin/contract/` | The contract's own unit tests, and the golden-file test for the event schema |
| `src/test/kotlin/maestro2/` | The Maestro 2 executor's own tests, for what the conformance suite does not check |
| `src/test/kotlin/conformance/` | The conformance suite, the executor that proves it, and each executor's conformance test |
| `src/test/kotlin/architecture/` | `ImportRulesTest`, which holds the module's import rules |

**The `contract` package imports only the Kotlin and Java standard libraries (`kotlin.*`, `java.*`), itself, and `maestro.utils.artifacts`.** That package of `maestro-utils` holds the artifact manifest types. The contract takes them from there because `Orchestra` uses them and can't depend on the module that wraps it. `maestro-utils` is the module both executors may import, and this one package is all of it the contract may. Everything in this module compiles together, so the compiler will not stop the contract from importing an executor or one of an executor's dependencies. `ImportRulesTest` does, by reading the import lines of the files under `src/main/kotlin/contract/`. A new package gets its own rule there, as one more test.

**The `maestro2` package imports nothing from the second executor's package.** It is the other kind of rule: a list of prefixes no import may start with, because what the Maestro 2 executor may import is most of the code base.

Three more tests there keep the import rules honest. Every main source file declares the package its folder says (`maestro.flowexecutor` plus the folder), so a file in another folder cannot join the `contract` package and be used without an import. Every Kotlin file is under `src/main/kotlin`, because Gradle would also compile one in `src/main/java`, where the rules do not read. And the main sources hold no Java file. The rules read `import` lines, several to a line included, and take comments out first, so an import behind a comment or with a comment inside it is seen. A name written out in full in the code, with no import, is not seen.

## The contract

- `FlowExecutor<Device>` has two methods. `readFlow` describes a flow without executing it and needs no device. `execute` executes a flow on a device and returns a `FlowExecutionResult`.
- `FlowListener` receives the five events of an execution: `FlowStarted`, `StepStarted`, `StepFinished`, `ArtifactWritten` and `FlowFinished`.
- `FailureCodes` is the list of strings that failures are named by, shared by every executor.
- An execution's files are described by the artifact manifest types in `maestro.utils.artifacts`. The result carries an `ArtifactManifest`, which is what `manifest.json` in the output directory holds, and an `ArtifactWritten` event names each file with its `ArtifactKind` and its step. A manifest entry with a count is a folder: it lists every file under it, the folder holds exactly that many files, and each file gets its own `ArtifactWritten`.
- The caller creates the output directory before it calls `execute`, and gives each execution a folder that holds nothing else.
- `FlowOptions` has one capture switch, `captureFullArtifacts`, as Maestro 2 has. When on, the executor captures a screenshot at every step, a recording of the screen for the whole execution, and a screenshot of the screen when the flow ends. When off, it captures only what the screenshot rule below asks for. Device logs have no option: an executor captures them on every execution. More switches can be added later if there is a need for them.
- When a step finishes `Failed`, other than cancelled, or `Warned`, the executor tries to capture a screenshot. If it gets one, it lists it and announces it with an `ArtifactWritten` of kind `SCREENSHOT` and that step's id. It may skip commands that never touch the device, such as configuration and defining variables. If the capture fails, the outcome is still reported and nothing is listed. Nothing is captured for a cancelled step.
- `manifest.json` is on disk in the output directory, complete, before `FlowFinished` is sent.
- A command gets one step each time it executes. A command inside a loop gets a new step on every pass, and one inside a retry on every attempt. A pass or an attempt gets no step of its own, so the events do not say where one ends. A step's parent is always a step of the command its own command is written inside, and a top-level command's step has none.
- A step that was open when the caller cancelled the flow finishes `Failed` with a `Cancelled` failure, and no step starts after the cancel. A loop, retry or subflow step that fails because a step inside it failed finishes `Failed` with that step's failure, unless its own command was told to carry on after a failure (in Maestro's flow syntax, a command marked optional). Then it finishes `Warned` with that failure, and the flow carries on.
- `Warned` means the command failed and the flow was told to carry on. Later commands execute, and the flow can still pass.
- A command that is skipped, such as one whose condition does not hold, gets one step, which finishes `Skipped`. The commands it holds get no step.
- `StepFinished.failure` is the outcome's failure for `Failed` and `Warned`, and null for `Passed` and `Skipped`.
- A step inside a retry whose command fails finishes `Failed`, with its failure and the usual try at a screenshot, even when a later attempt passes. The retry's step then finishes `Passed` and the flow can pass. So a `Failed` step can appear in a flow whose verdict is `Passed`: only the result's verdict says whether the flow failed.
- `InvalidFlowException`'s message is built from its diagnostics, one line each, so a log that prints only the message says what is wrong.
- A step id is an `Int` that counts the steps of one execution from 0. A command id is a JSON Pointer into what `readFlow` returned. `CommandIds` builds command ids and gives a command's parent, and `FlowInfo.commandAt` resolves one.

The KDoc on each type says what an executor must do with it. `FlowFile.id` is an extension property, so it needs its own import: `import maestro.flowexecutor.contract.id`.

## The event schema

The events and every type they carry are pinned by `src/test/resources/flow-event-schema.golden.txt`. `FlowInfo` and `CommandInfo` are pinned there too: a command id is a JSON Pointer made of their field names (`/commands/1/subflow/commands/0`), so renaming one of those fields changes the ids events carry. The four manifest types (`ArtifactManifest`, `ArtifactEntry`, `ArtifactKind`, `ArtifactFormat`) are pinned too, though they live in `maestro-utils`. So adding an `ArtifactKind` changes the golden file, on purpose: the backend has to support a kind before an executor writes it. A change to any of them fails `FlowEventSchemaTest` until the golden file is updated. The golden file renders a class from its primary constructor, so another test there requires that a schema class has no property anywhere else. A third requires that a schema class declares no function: one named `getX()` or `isX()` would be a property to a serialiser that reads Java beans, and the golden file would not show it. The schema also has a version, `FLOW_EVENT_SCHEMA_VERSION`. It stays 1 until version 1 has been released. After that it is increased with every such change. The build does not check that: the test's failure message says so, and the version is the first line of the golden file, so a reviewer sees whether it moved.

## The conformance suite

`FlowExecutorConformanceTest`, in `src/test/kotlin/conformance/`, is an abstract JUnit 5 class. Each executor runs the suite against itself: its conformance test lives in the same folder, subclasses the suite, and supplies a `ConformanceHarness` with the executor, a fake device, and the executor's own flow text for each scenario. `ScriptedExecutorConformanceTest` is an example.

The suite checks twenty-one rules of the contract, and only these:

1. Steps pair up.
2. Step ids increase.
3. `FlowFinished` always fires.
4. A throwing listener does not change the verdict.
5. `execute` throws only a cancellation.
6. The command ids `readFlow` gives are the ones `execute` reports.
7. Steps nest under their parents.
8. The manifest always exists.
9. Everything is listed.
10. The workspace is never written to.
11. Artifacts are announced.
12. A failed step has its screenshot.
13. An announcement is true to the manifest.
14. A cancel ends the steps.
15. A failure stops the commands after it.
16. A failed flow says why.
17. A command has one step each time it executes.
18. A warned step lets the flow carry on.
19. A step that fails inside a retry is `Failed`, and the retry can still pass.
20. A step that holds a failed step fails with its failure.
21. A step's failure field agrees with its outcome.

The contract has more rules than these twenty-one. "What the suite does not check" below lists the rest, which an executor has to cover in its own tests.

The suite calls `harness()` once for each test and uses that harness for everything the test does: several executions and `readFlow` calls, one after another. Each execution gets a new device from `device()`. The suite writes each scenario's files into a temporary workspace and executes the main one. It gives each execution a new, empty output directory, which exists before `execute` is called, and reads it afterwards. It also compares the workspace before and after. It asserts only on the events the executor sends, the results it returns, what `readFlow` says, what is in that directory and whether the workspace changed. It never reads the flow text or the device, so the flow can be written in any format and the fake device can be anything the executor accepts.

### The scenarios

A "top-level command" is a command in the flow's own list of commands, not one in a hook, a loop or a subflow.

| Scenario | The flow |
|---|---|
| `Passes` | At least two top-level commands, none of which holds other commands. Every step passes and has no parent. A command may be skipped instead: it still has its one step, which finishes `Skipped` |
| `SecondStepFails` | At least three top-level commands. The first passes, the second fails and nothing absorbs the failure, the rest do not execute. The first command may be a retry with a step inside it that finishes `Failed`, as long as the retry passes. The second command must be one that touches the device, such as an assertion or a tap, and must hold no other commands. The executor tries to capture a screenshot when it fails, so the fake device must be able to take one |
| `LoopOfThreePasses` | One top-level command, a loop, with one command inside it, which executes three times. Every step passes. The loop command has exactly one step, and each of the three steps inside has it as its parent |
| `SubflowUsedTwice` | Two top-level commands that each run the same subflow file. The subflow has at least one command. Every step passes. Each of the two commands has exactly one step, and each of that use's subflow steps has it as its parent |
| `WaitsUntilCancelled` | The first step waits on the fake device for longer than a test would (minutes), so the suite can cancel during it. The suite expects that step to finish `Failed` with a `Cancelled` failure, and no step to start after the cancel |
| `DoesNotLoad` | A flow the executor cannot load, such as one with a command that does not exist |
| `CarriesOnAfterAFailure` | Exactly three top-level commands, none of which holds other commands. The first passes. The second fails and was told to carry on after a failure (in Maestro's flow syntax, a command marked optional). The third passes, and the flow passes. The second command must be one that touches the device, and the fake device must be able to take a screenshot |
| `RetryPassesAtSecondAttempt` | One top-level command, a retry, with one command inside it. The command inside fails in the first attempt and passes in the second, so the retry and the flow pass. The harness's fake device has to make that happen, for example with an element that is missing the first time it is asked for and there the second. The command inside must touch the device, and the fake device must be able to take a screenshot |
| `FailsInsideACommand` | At least three top-level commands. The first passes. The second holds exactly one command, which fails: it is a loop (one pass is enough) or a command that runs a subflow file with one command and no hooks. Nothing carries on after the failure, so the rest do not execute and the flow fails. The command inside must touch the device, and the fake device must be able to take a screenshot |

**The scenarios require two things of every executor's flow format:** a way to tell a command to carry on after a failure (`CarriesOnAfterAFailure`) and a way to retry a command (`RetryPassesAtSecondAttempt`). An executor without either cannot pass the suite.

A flow may nest deeper than its scenario asks, such as a loop inside the subflow. That is welcome: the suite checks the parent of every step in every scenario, however deep. The scripted executor's `SubflowUsedTwice` subflow holds a loop for that reason. In the five scenarios where the flow passes, every command that is not inside a loop or a retry must execute exactly once, the commands of a subflow included, because the suite expects exactly one step for each. So such a flow has no command that is skipped together with what it holds.

Before it checks a rule, the suite checks that the flow did what its scenario asks: `Passes`, `LoopOfThreePasses` and `SubflowUsedTwice` must end with the verdict `Passed`, `SecondStepFails` and `FailsInsideACommand` with `Failed`, and `readFlow` must throw `InvalidFlowException` for `DoesNotLoad`. The tests that read the second command of `SecondStepFails` and of `CarriesOnAfterAFailure` also check that `readFlow` gives it no subcommands and no subflow. The four tests of `CarriesOnAfterAFailure` also check that the flow has exactly three top-level commands and that the third is not skipped. The retry's tests check that the first command of `RetryPassesAtSecondAttempt` holds exactly one command, and that the command inside did not simply pass at its first attempt (which points at the fake device), and the inner failure test that the second command of `FailsInsideACommand` does. The verdict of `CarriesOnAfterAFailure` and of `RetryPassesAtSecondAttempt` is not checked this way: that those flows pass is a rule, so a wrong verdict there is reported by the rule's test and may be the executor's doing or the flow's. A flow that does not do what its scenario asks is reported with a message that starts with ``Scenario `<name>`:``, which points at the harness and not at the executor.

In `WaitsUntilCancelled` the suite waits up to 30 seconds for the first `StepStarted`, cancels the execution, and waits up to 30 seconds for it to end. In every other scenario it waits up to 30 seconds for the execution to end. An executor that hangs fails the test, with a message that names the scenario, instead of hanging the build.

The suite's listener suspends before it records each event, as a listener that writes to a file or a socket would. A suspending call made from a cancelled coroutine is cancelled before it does anything. So an executor has to send the events that follow a cancel from where the cancel cannot interrupt them (`withContext(NonCancellable)`), or the suite will not see them.

### The rules

| Rule | Test | What it checks |
|---|---|---|
| Steps pair up | `steps pair up` | Every `StepStarted` is followed by exactly one `StepFinished` with the same step id, in every scenario, including the cancelled one |
| Step ids increase | `step ids increase` | The step ids are 0, 1, 2 and so on, in the order the steps start, with no gap and no repeat |
| `FlowFinished` always fires | `flow finished always fires` | Every execution sends exactly one `FlowFinished`, as its last event. It carries the result `execute` returns |
| | `flow finished fires after a cancel` | A cancelled execution ends with a `FlowFinished` whose verdict is `Cancelled` and whose failure is a `Cancelled` |
| | `a flow that does not load still finishes` | A flow that does not load sends no `FlowStarted` and one `FlowFinished`. Its verdict is `Failed` and its failure is a `FlowInvalid` with diagnostics |
| A throwing listener does not change the verdict | `a throwing listener does not change the verdict` | With a listener that throws from every method, `execute` does not throw and the verdict is the same |
| `execute` throws only a cancellation | `execute returns a result unless it is cancelled` | `execute` returns, and does not throw, in every scenario but the cancelled one |
| | `execute rethrows a cancellation` | A cancelled `execute` throws the `CancellationException` |
| Command ids match | `command ids match between readFlow and execute` | Every command `readFlow` gives has an id that `commandAt` resolves to that same command. Every command id on a `StepStarted` resolves to a command in what `readFlow` gives, and the step's file and start line are that command's. `readFlow` gives the same ids each time |
| | `a loop gives one step per pass with the command's id` | The command inside a loop of three passes has three steps, all with its command id |
| | `a subflow used twice gives two sets of command ids` | The two uses of one subflow file have different command ids, and the execution reports steps for both |
| Steps nest under their parents | `a step's parent is a step of the command its command is inside` | In every scenario that loads, each step's parent is read off its command id (`CommandIds.parentOf`). A step of a command inside another command, or inside a subflow, names a step of that command, or of the command that runs the subflow. A step of a top-level command has no parent. The parent must be a step of exactly that command, so a step whose parent is a step of its own command fails |
| | `a loop has a step, which is the parent of the steps inside it` | The loop command has exactly one step, the command inside it has exactly three, and each of the three names the loop's step as its parent |
| | `a command that runs a subflow has a step, which is the parent of the subflow's steps` | Each of the two commands that run the subflow has exactly one step, and each step of the subflow's own commands for that use names it as its parent |
| | `a top-level step has no parent` | Every step of a flow of plain top-level commands has a null parent |
| | `a parent is a step that is still open` | In every scenario, a parent names a step that started earlier and had not finished, and a step does not finish while a step that named it as parent is still open |
| The manifest always exists | `the manifest is written and is the result's artifacts` | In every scenario, including the cancelled one and the flow that does not load, `manifest.json` is a file in the output directory, and it reads as the artifacts of the result `FlowFinished` carries. It was already a file when `FlowFinished` arrived, and it holds the same bytes afterwards. The suite's listener reads it at that moment |
| Everything is listed | `every file in the output directory is listed and every listed file exists` | In every scenario, every entry's file exists, or its folder exists and holds as many files as its count, at any depth. Every file in the output directory but `manifest.json` is one the manifest lists. An entry with a count is a folder, and it lists every file under it. No manifest path is absolute or has a `..` segment. Nothing in the output directory is really somewhere else: `manifest.json`, every file and every folder is in the directory by its real path, so a symbolic link to outside fails, listed or not |
| The workspace is never written to | `the workspace is unchanged` | In every scenario, every file and directory under the workspace root is the same, byte for byte, after the execution as before it |
| Artifacts are announced | `every listed file is announced once before FlowFinished` | In every scenario, the paths of the `ArtifactWritten` events before `FlowFinished` are exactly the files the manifest lists, each once. A folder entry lists every file under its folder, so each of those needs its own event |
| A failed step has its screenshot | `a failed step has a screenshot` | In `SecondStepFails` only: the second command (`/commands/1`) has exactly one step, it finishes `Failed` with a failure other than `Cancelled`, and an `ArtifactWritten` of kind `SCREENSHOT` carries its step id. Nothing is asked of other commands' steps or of other scenarios |
| | `a warned step has a screenshot` | In `CarriesOnAfterAFailure`, an `ArtifactWritten` of kind `SCREENSHOT` carries the id of the second command's one step |
| | `a failed attempt has a screenshot` | In `RetryPassesAtSecondAttempt`, an `ArtifactWritten` of kind `SCREENSHOT` carries the id of the first step of the command inside the retry |
| | `a step that fails inside another command has a screenshot` | In `FailsInsideACommand`, an `ArtifactWritten` of kind `SCREENSHOT` carries the id of the step that failed inside the second command. Nothing is asked of the second command's own step: an executor may capture one for it too |
| An announcement is true to the manifest | `an announcement names a step that started and the kind of its entry` | In every scenario, a step id on an `ArtifactWritten` is the id of a step that started, before or after the announcement. The event's kind is the kind of the manifest entry that lists its file |
| A cancel ends the steps | `a step that is open when the flow is cancelled finishes as cancelled` | In `WaitsUntilCancelled`, every step that started has a `StepFinished`, and each step that was open when the suite cancelled finishes `Failed` with a `Cancelled` failure |
| | `no step starts after a cancel` | In `WaitsUntilCancelled`, no `StepStarted` arrives after the first `StepFinished` whose failure is a `Cancelled`. This is read from the events alone, so it does not depend on when the suite's cancel arrived |
| A failure stops the commands after it | `a failure stops the commands after it` | In `SecondStepFails`, after the step of the second command (`/commands/1`) finishes `Failed`, no step of another command in the flow's commands starts. A hook's may. A step inside the first command that finishes `Failed` earlier is not read: a command inside a retry may fail in an attempt and the retry still pass |
| | `a failure inside a command stops the commands after it` | In `FailsInsideACommand`, after the step inside the second command finishes `Failed`, no step of another command in the flow's commands starts. A hook's may |
| A failed flow says why | `a failed flow carries the failure that decided it` | In `SecondStepFails` and `FailsInsideACommand`, the result `FlowFinished` carries has the verdict `Failed` and a failure. In `FailsInsideACommand` that failure equals the failure of the step that failed inside the second command |
| A command has one step each time it executes | `a command that executes once has one step` | In the five scenarios where the flow passes, every command that is not inside a loop or a retry has exactly one step: the flow's commands and hooks, and those of each subflow. In `SecondStepFails` and `FailsInsideACommand`, the first and the second command have exactly one step each. How many steps a command inside a loop has is the loop test's to check, and inside a retry nothing checks it |
| A warned step lets the flow carry on | `a step whose command was told to carry on finishes Warned` | In `CarriesOnAfterAFailure`, the second command (`/commands/1`) has exactly one step, and it finishes `Warned` with a failure other than `Cancelled` |
| | `the flow carries on after a warned step` | After that step has finished, at least one step of the third command (`/commands/2`) starts, and each finishes `Passed` |
| | `a flow that carried on after a failure passes` | The result `FlowFinished` carries has the verdict `Passed` and no failure |
| A step that fails inside a retry is `Failed`, and the retry can still pass | `a retry has one step, and its command a step for each attempt` | In `RetryPassesAtSecondAttempt`, the retry has exactly one step, the command inside it has exactly two, and both name the retry's step as their parent |
| | `a failed attempt is Failed and the retry passes` | The first of those two steps finishes `Failed` with a failure other than `Cancelled`, before the second starts. The second finishes `Passed`, and so does the retry's step. The result has the verdict `Passed` and no failure |
| A step that holds a failed step fails with its failure | `a step that holds a failed step fails with its failure` | In `FailsInsideACommand`, the second command and the command inside it have exactly one step each, and the inner step names the other as its parent. The inner step finishes `Failed` with a failure other than `Cancelled`, and first. The second command's step finishes `Failed` with an equal failure: the same class, code, message, detail and every other field |
| A step's failure field agrees with its outcome | `a step's failure field agrees with its outcome` | In every scenario, every `StepFinished` has a `failure` field equal to its outcome's failure when the outcome is `Failed` or `Warned`, and null when it is `Passed` or `Skipped` |

Three things follow from how these are checked:

- **Every step's command id must be one `readFlow` reports.** A step for a command that is not written in the file fails the suite. Such a command gets no command id and no step.
- **A step that holds a failed step carries an equal failure, in every field.** An executor that wraps another one cannot add context to the failure on the way up, such as the name of the loop or the subflow: the holder's failure and the flow's failure must equal the inner step's.
- **A step's file is compared with its command's as a normalized absolute path.** The suite's workspace root is a real path, with no symbolic link in it, so an executor that resolves links and one that does not report the same paths.

### What the suite does not check

An executor has to cover these in its own tests:

- That every event carries the flow id.
- `FlowStarted`: that it fires for a flow that loads, that no step is sent before it, and what it carries.
- That nothing is written outside the output directory and the workspace, such as a temp folder or the working directory.
- That `manifest.json` follows the published schema, beyond reading as an `ArtifactManifest`: the `$schema` value and the metadata keys.
- What is captured when, apart from the four screenshots the rules table names: the hierarchy beside a screenshot, what `captureFullArtifacts` adds (a screenshot at every step, the recording, the screenshot when the flow ends), device logs and the Maestro log. The suite always leaves `captureFullArtifacts` off.
- The rest of the screenshot rule: that a capture which fails leaves the outcome reported and nothing listed, that nothing is captured for a cancelled step, and the screenshots of the steps around a failed step. The suite's fake device can always take a screenshot.
- A warned parent: a step that finishes `Warned` because a step inside it failed and its own command was told to carry on. No scenario has one.
- The outcome of a retry's step when every attempt fails, and of a step that holds a failed step more than one level up.
- How many steps a command has inside a retry other than the one in `RetryPassesAtSecondAttempt`, and inside a loop other than the one in `LoopOfThreePasses`.
- That a screenshot is a picture. A file of no bytes passes.
- The manifest beyond its entries' kinds and paths: `sizeBytes`, `format`, and two entries for one file.
- Files written beside the output directory, which nothing lists. Empty directories in the output directory.
- A workspace file rewritten with the same bytes, or with another modification time or other permissions.
- That an `ArtifactWritten` carries the right flow id.
- That an artifact is announced only once its file is complete. Nothing checks when a file was finished, only that it is there at the end.
- What an executor does when the output directory does not exist or is not empty. The suite always gives a new, empty one that exists.
- That the `contract` package imports only the four manifest types. The import rule admits the whole `maestro.utils.artifacts` package, which also holds the collector and the writer. The golden file is what keeps the schema to the four types.
- Which failure gives which verdict, and the failure codes.
- `FlowOptions`, `FlowFile` and the manifest's metadata keys. The golden file pins what the events, `FlowInfo` and `CommandInfo` reach, and these are not among it.
- A listed file that is only written after `FlowFinished`. The suite reads the output directory once the execution has ended.
- A step that starts after the caller's cancel and before the open step finishes as cancelled. The cancel test reads from the first `StepFinished` with a `Cancelled` failure.
- That `StepStarted.description` has values filled in.
- Step outcomes other than the ones the rules table names.
- A command that is skipped together with the commands it holds: that it has one `Skipped` step and they have none. One variant of the scripted executor's harness has a skipped command, which holds nothing.
- Hooks: that a hook gets no step of its own, and which parent a hook's commands have. No scenario has hooks.
- The step of a command with inline commands. No scenario has to have one. The parent of every step is checked wherever a harness's flows have them.
- That `readFlow` and `execute` share no state. The suite uses one executor for both.
- Commands an executor inserts that the flow does not contain. The suite sees one only if a harness's flow makes the executor insert it.
- What the other listeners receive after one listener throws.
- `lines` and the other options.
- `readFlow` beyond command ids, files and lines: names, tags, the list of files, warnings.

### Writing a bundle that passes

The caller creates the output directory. The executor writes every file through `ArtifactCollector` and ends with `ArtifactManifestWriter`, both in `maestro.utils.artifacts`, so the manifest lists exactly what was written. `ScriptedFlowExecutor` does this, in short:

```kotlin
val collector = ArtifactCollector(options.outputDir)

// For each file: allocate it, write it, then announce it.
val path = "${BundleLayout.STEP_SCREENSHOTS_DIR}/step-001${BundleLayout.SCREENSHOT_EXTENSION}"
collector.allocate(ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, path).writeBytes(screenshot)
listener.onArtifactWritten(ArtifactWritten(flowId, stepId, ArtifactKind.SCREENSHOT, path))

// At the end, also after a cancel and for a flow that does not load: the manifest, then FlowFinished.
val manifest = collector.manifest()
ArtifactManifestWriter.write(options.outputDir, manifest)
listener.onFlowFinished(FlowFinished(flowId, FlowExecutionResult(verdict, failure, manifest), Instant.now()))
```

Allocate every file through the collector, under the folder constant `BundleLayout` has for its kind. The collector lists some kinds (`SCREENSHOT`, `SCREEN_HIERARCHY`, `TAKE_SCREENSHOT`, `SCREENSHOT_DIFF`, `START_SCREEN_RECORDING`) as one entry: the kind's folder, with a count of the files it allocated for that kind, wherever they went. So a file of such a kind that is allocated somewhere else, a file of another kind put in that folder, or a file written there without the collector makes the count and the folder disagree, and "everything is listed" fails.

After a cancel, send these events from where the cancel cannot interrupt them (`withContext(NonCancellable)`).

To read `manifest.json` with Jackson, use the Kotlin module and allow unknown properties, because the file starts with `$schema`. Nothing else needs configuring: `Bundle.readManifest` in the suite does it.

### Open questions

The contract does not say these yet, and the suite checks none of them:

- What an executor does when a listener throws a `CancellationException`. The contract says a listener that throws is logged and changes nothing. It does not say whether a cancellation thrown by a listener is one of those or a cancel of the execution.
- The fields of `StepFinished.evidence`. The event has no such field yet.
- What an executor does with a `scriptHttpProxy` it cannot use.

### How the suite itself is tested

`ScriptedFlowExecutor`, in this module's tests, is a small executor for a line-based script. It follows the contract, and it can be told to break it in one way at a time. `ConformanceSuiteCatchesFaultsTest` runs the suite against each broken version and checks exactly which tests fail. Two versions are not broken, and no test may fail for them. One has a skipped command in the `Passes` flow, with its one `Skipped` step. The other starts the `SecondStepFails` flow with a retry whose command fails in the first attempt and passes in the second. The step that failed stays `Failed`, the retry's step passes, and the second command still executes. The second version keeps the test that a failure stops the commands after it from reading a failure inside the first command. The rule itself, that a `Failed` step does not by itself fail the flow, is checked by `RetryPassesAtSecondAttempt`.

Every test has been seen failing for at least one broken version. Not every assertion inside a test has. These have no broken version of their own yet:

- `steps pair up`: a `StepFinished` with no earlier `StepStarted`, and a step that finishes twice.
- `flow finished fires after a cancel`: a `Cancelled` verdict with a failure of another class.
- `a flow that does not load still finishes`: a verdict other than `Failed`.
- `execute rethrows a cancellation`: an exception that is not a `CancellationException`.
- `a subflow used twice gives two sets of command ids`: a count of subflow uses other than two, a use with no command ids, and steps reported for the first use only.
- The loop and subflow parent tests: a count of loops or subflow uses other than expected.
- `a command that executes once has one step`: a hook's command, and a subflow's command, with two steps. Only a top-level command with two has been seen failing by itself.
- `every file in the output directory is listed and every listed file exists`: an entry whose folder does not exist, and a link that leads nowhere.
- `the manifest is written and is the result's artifacts`: a `manifest.json` that changes after `FlowFinished`.
- The check that the second command of `SecondStepFails` holds no other commands: a second command that runs a subflow. A loop has been seen failing.
- The check that the second command of `CarriesOnAfterAFailure` holds no other commands, the check that the retry holds exactly one command, and the check that the second command of `FailsInsideACommand` does. None has a harness that gets it wrong.
- `a step that holds a failed step fails with its failure`: an inner step that is not `Failed`, by itself. `FailsInsideACommand` with a subflow in place of the loop has not been run.
- `a failed attempt is Failed and the retry passes`: a second attempt that is not `Passed`, a first attempt that finishes after the second starts, and a verdict other than `Passed`.
- `the flow carries on after a warned step`: a third command whose step does not finish `Passed`.
- `a failed step has a screenshot`: a screenshot announced with another kind.
- `the workspace is unchanged`: a file that is deleted, and a directory that appears. `BundleTest` covers the directory in the snapshot itself.
- The 30-second limits, and a scenario flow whose main file is missing.

A new assertion gets a broken version there first, so it is seen failing before it is relied on.

## The Maestro 2 executor

`Maestro2FlowExecutor`, in `src/main/kotlin/maestro2/`, is a `FlowExecutor<maestro.Maestro>`. Its device is a connected `Maestro`, which the caller opens and closes. It adds no behaviour to a flow: it loads the flow with the existing parser, executes it with one `Orchestra`, and translates what `Orchestra` reports. It is the one place where `MaestroCommand` objects and Maestro 2's exception classes stop, so nothing past it reads either.

| File | What it does |
|---|---|
| `Maestro2FlowExecutor.kt` | The executor. Builds the `Orchestra`, decides the verdict, and ends every execution the same way: manifest, the remaining `ArtifactWritten` events, `FlowFinished` |
| `FlowLoader.kt` | Loads a flow with `YamlCommandReader` and `MaestroFlowParser`, and builds the `FlowInfo`. `readFlow` and `execute` both start here and keep nothing, which is why they give the same ids |
| `StepTracker.kt` | An `OrchestraListener` that turns `Orchestra`'s callbacks into `FlowStarted`, `StepStarted`, `StepFinished` and the step screenshots' `ArtifactWritten` |
| `Failures.kt` | The table from what Maestro 2 throws to the contract's failures and verdicts |
| `EventSender.kt` | Calls the listeners, and explains how they are awaited |
| `ArtifactBundle.kt` | Reads the bundle `Orchestra` wrote, and writes the manifest when `Orchestra` did not |
| `ScriptHttpProxy.kt` | The HTTP client for a flow's scripts when `scriptHttpProxy` is set |

### What it decides where the contract leaves a choice

- **Which commands get a step.** A command written in a file gets a command id and a step each time it executes. The parser inserts commands of its own: one that applies the flow's config, and one that defines variables in front of a flow with an `env` and in front of each inline command of a `runFlow` or `retry` with an `env`. Those get no command id and no step, and they are left out before positions are counted. A file one of them writes is announced with no step.
- **Containers.** A `repeat`, a `retry` and a `runFlow` get one step each time they execute, which is the parent of the steps inside. A pass and an attempt get none: a `retry` has one step for all its attempts, and each attempt's commands get new steps under it. A hook gets no step. A hook command's parent is the step of the command that runs the subflow, or nothing at the top level.
- **Outcomes.** A failed command ends the flow: the executor never asks `Orchestra` to continue. An `optional` command that fails is `Warned` with the failure it would have had, and so is an `optional` `runFlow`, `repeat` or `retry` whose command failed: it carries that command's failure, the same object. `Orchestra` downgrades only a `MaestroException` this way, so a script error inside an optional command still fails the flow. A command whose `when` is false, and a `repeat` that makes no pass, is `Skipped`.
- **Failures.** `Failures.kt` holds the table, and `Maestro2FailureMappingTest` has a row for every `MaestroException`, so a new one needs a decision. In short: a command that did not get what it expected is `ExpectationFailed`, an app crash is `AppCrashed` with the failed step's failure inside, a command that cannot be executed as written is `FlowInvalid`, a script that threw is `ScriptFailed`, a lost device is `DeviceUnavailable`, and anything else is `InternalError`. `app_unresponsive` and `script_http_unreachable` are never produced, because Maestro 2 cannot tell them apart from other failures.
- **The capture switch.** `FlowOptions.captureFullArtifacts` is `Orchestra`'s switch of the same name, passed on as it is: a screenshot at every step, a recording of the screen for the whole execution, and a screenshot when the flow ends, which belongs to no step. `Orchestra` collects device logs on every execution.
- **The app id option.** `FlowOptions.appId` is used when the flow's own `appId` is blank. It is what `FlowStarted` reports and what crash reports are collected for. The parser refuses a flow with neither `appId` nor `url`, and `launchApp` takes the flow's app id when the flow is loaded, so the option does not reach either.
- **`lines`.** Only the top-level commands that start on those lines execute, with the ids they have in the whole flow. The hooks do not execute. The flow's config and `env` still apply.
- **A script proxy that cannot be used.** The proxy must be an `http` URI with a host and a port. With any other, a flow that loads sends `FlowStarted` and ends `Errored` with an `InternalError` that says what is wrong with the URI, and no command executes.
- **Env.** A flow sees `FlowOptions.env`, its own `env`, and `MAESTRO_FILENAME`. The executor does not read the shell's environment.
- **An `env` that does not evaluate.** It fails the flow, as it does for `maestro test`, with the failure the expression gave (a script error is `ScriptFailed`) and no step for it. `FlowStarted` still fires, because the flow loaded. For the flow's own `env`, neither the `onFlowStart` hook nor the commands execute, and the `onFlowComplete` hook does. For the `env` of a `runFlow` or a `retry`, of a file or of inline commands, that command's step fails and nothing inside it executes, its hooks included. `Orchestra` ignores the answer of its failure callback for the command that defines an `env`, so the executor throws the failure from the callback, which is what the CLI's runner does.
- **Abandoned steps.** `Orchestra` reports no finish for a command that lost the device or was cancelled from inside, nor for the commands around it, and still executes the `onFlowComplete` hooks. So a step's parent is the nearest open step of the command its command id says it is inside (`CommandIds.parentOf`), not the last step that opened. The abandoned steps finish at the end, innermost first, `Failed` with the failure that ended the flow.
- **Listeners.** `Orchestra`'s callbacks are not `suspend`, so a listener is awaited by blocking inside the callback. `Orchestra` does nothing until the callback returns, so each event is handled before the flow moves on. The listeners are called on the thread the callback is on, which is the thread the execution's coroutine is running on at that moment, each call in a `runBlocking` of its own. `FlowFinished`, and the files announced just before it, are sent from the execution's coroutine without blocking. Whatever a listener throws, an `Error` or a `CancellationException` included, is logged, cancels nothing, and does not keep the event from the listeners after it.
  - *A caller inside `runBlocking`*, as a command line is: a `runBlocking` started on that thread shares its event loop. So a listener may send to a channel that another coroutine of the caller's `runBlocking` reads, or switch to the caller's context, and the execution goes on. `Maestro2CallerThreadTest` covers both.
  - *A caller on `Dispatchers.Default` or `Dispatchers.IO`*: a listener may switch to either. Another thread takes it.
  - *A caller on any other dispatcher that runs one thing at a time* can wait for itself: a single-threaded executor used as a dispatcher, or `limitedParallelism(1)` of any dispatcher. The thread, or the one slot, is held by the blocked callback. A listener that switches to that same dispatcher, or waits for a coroutine on it, never returns, and neither does `execute`. A listener that switches anywhere else is fine. Seen with a probe, not kept as a test, because a test of it leaves a blocked thread behind.
  - *Interrupts.* The thread's interrupt flag is taken down before the listeners are called and put back afterwards, because `runBlocking` runs nothing on a thread that is already interrupted. So an interrupt that came before an event drops nothing and is still set afterwards. An interrupt that arrives during a listener's call can cut that one call short: it is logged like a listener that threw, the listeners after it still get the event, and the flag is set afterwards. Nothing in Maestro interrupts that thread: calls to the device are interrupted on IO threads.
- **Console output.** A step gets the lines printed while its command was the innermost one executing, which `Orchestra` tells its listeners line by line (`OrchestraListener.onCommandLogMessage`). What a `repeat`'s condition prints is on the `repeat`'s step. The log messages in `Orchestra`'s command metadata are not used: those are collected on the top-level command, as the CLI shows them.
- **AI commands.** The constructor takes the engine they ask (`aiPredictionEngine`), or the key of the service (`apiKey`). An AI assertion is optional unless the flow says otherwise, so one that fails is `Warned` by default. Its failure is `ExpectationFailed` with the engine's reasoning in the message, and the screenshot it judged is listed as `AI_ANALYSIS` with the step's id.
- **One execution at a time in a JVM.** While a flow executes, `Orchestra` captures what the process logs into that flow's `maestro.log`. Two executions that overlap would log into each other's bundle, so a caller runs them one after another.
- **The manifest.** `Orchestra` writes the bundle and `manifest.json`. When it wrote no manifest (the flow did not load, or the execution ended before `Orchestra` got that far), the executor writes one that lists what the output directory holds. The result's artifacts are always read back from the file. Nothing that goes wrong with the output directory at the end keeps `FlowFinished` from being sent: a folder that cannot be read is logged and left out.

### What Orchestra does that shows through

These are `Orchestra`'s, and the executor reports them as they are:

- `Orchestra` executes a subflow's commands only when its `onFlowStart` hook changed something on the device. After a hook that only asserts, it skips them, and the `runFlow` passes. The events then show a `Passed` step for the `runFlow` and steps for the hooks' commands, and none for the subflow's own commands, which did not execute. The conformance harness's subflow hook presses back for that reason, so that every written command executes once.
- With a screenshot at every step, the screenshot of a step that then fails is announced when it is taken, and `Orchestra` writes the screen at the failure over the same file afterwards.
- After the device went away inside a subflow, `Orchestra` still executes that subflow's `onFlowComplete` hook. When the hook fails, which it usually does with no device, `Orchestra` reports the hook's failure for the `runFlow` in place of the lost device. An `optional` `runFlow` is then `Warned`, the flow goes on and can end `Passed`. The step that lost the device finishes `Failed` with an `internal_error` that says it was still open when the step around it finished, and no `DeviceUnavailable` appears anywhere. Inside a `retry`, the attempt is made again. Two tests named "known limit" in `Maestro2AbandonedStepsAndEnvTest` pin this as it is today.
- `FlowStarted.appId` is null when the flow's `appId` is an expression and the flow's `env` does not evaluate. `Orchestra` evaluates the app id after the `env`, so the executor never learns which app the flow names. The text as written is not an app id, and `FlowOptions.appId` is not what the flow would have used, so neither is reported. A third "known limit" test pins it.
- A `FlowOptions.env` value that holds a `${…}` expression is evaluated like a flow's own `env`. One that does not evaluate fails the flow, `Failed` with `ScriptFailed`, and no command executes.
- A cancel during an `onFlowComplete` hook waits for `Orchestra`'s end-of-flow captures before `execute` returns.
- `Orchestra`'s `assertScreenshot` writes a temp file in the system's temp directory, outside the output directory. That is how it behaved before this executor, and the executor does not change it. The executor's own test of where an execution writes covers the workspace, the working directory and the folder beside the output directory, with a flow that holds no `assertScreenshot`.

### Its tests

`Maestro2ExecutorConformanceTest`, in `src/test/kotlin/conformance/`, runs the suite. Its flows nest deeper than the scenarios ask and carry `env` blocks and hooks, so the suite sees inserted commands and hook steps. The tests in `src/test/kotlin/maestro2/` cover what the suite does not check. All of them execute real flows against `FakeDriver` from `maestro-test`, through a real `Maestro` and a real `Orchestra`.

`FakeDevices.device()` gives every test the same device: one screen with the text `Hello`, and one installed app. It waits forever on one link, `wait://until-cancelled`, and only there. It shows a second text, `Here at the second attempt`, from the first screenshot it takes: the executor takes one for a failed step, so a command that looks for that text fails once and passes when it is retried. So the harness gives the suite the same device for every scenario, and the flow decides whether it waits or retries.

```bash
./gradlew :maestro-flow-executor:test                                              # everything in the module
./gradlew :maestro-flow-executor:test --tests '*Maestro2ExecutorConformanceTest'   # the suite against this executor
./gradlew :maestro-flow-executor:test --tests 'maestro.flowexecutor.maestro2.*'    # its own tests
```
