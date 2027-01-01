# maestro-flow-runner

The flow suite runner. It finds a workspace's flows, selects and orders them into a suite, and runs the suite one flow after another through a `FlowExecutor` (the contract in `maestro-flow-executor`). `maestro test` and the MCP server's `run` tool in `maestro-cli` run their flows with it.

```kotlin
val workspace = Workspace(root)

// The client chooses the config. Nothing falls back silently: each branch is a decision the client makes.
val config = when {
    givenConfigFile != null -> FlowSuiteConfig.fromFile(givenConfigFile)   // a file the client was given
    applyWorkspaceConfig -> workspace.configFile?.let(FlowSuiteConfig::fromFile) ?: FlowSuiteConfig()
    else -> FlowSuiteConfig()                                              // no file: the defaults
}.withCallerTags(includeTags, excludeTags)                                 // the client's own tags, in front

val suite = workspace.loadFlowSuite(config, executor, within = paths)
val result = SequentialFlowSuiteRunner().run(suite, executor, device, optionsFor, listeners)
```

`workspace.configFile` only says where the workspace's config file is. Whether to apply it is the client's call: the planner, for one, applies no config file to a single flow file unless it was given one.

**Add tags with `withCallerTags`, or with `copy`, never by building a new config.** A config read from a file remembers the file (`FlowSuiteConfig.file`), and `loadFlowSuite` needs it to keep that file out of the flows. `withCallerTags` keeps it, and puts the caller's tags in front of the config's, which is the order the "tags did not match" error has always listed them in.

## Layout

The module's root package is `maestro.flowrunner`. Folders leave that prefix out, as in `maestro-flow-executor`, so the files in `src/main/kotlin/` are in the package `maestro.flowrunner`.

| File | What it holds |
|---|---|
| `Workspace.kt` | `Workspace`: a root folder. It finds flow files, makes `FlowFile`s, says where the config file is, and has `loadFlowSuite` |
| `FlowSuiteConfig.kt` | `FlowSuiteConfig` and `ExecutionOrder`: the suite that is wanted, as globs, tags and flow names. Plain data with defaults. `FlowSuiteConfig.fromFile` reads one from a config file |
| `FlowSelection.kt` | `filterByTags` and `order`: the two steps of `loadFlowSuite` that are pure functions of the list of candidates and what was read of each |
| `FlowSuite.kt` | `FlowSuite`: resolved flow files only. `orderedFlows`, `orderedFlowsContinueOnFailure`, `otherFlows` |
| `FlowSuiteLoadException.kt` | `FlowSuiteLoadException`, and `InvalidFlowsException` for flows that do not load |
| `FlowSuiteRunner.kt` | `FlowSuiteRunner`, the interface a client's tests can fake, and `SequentialFlowSuiteRunner` |
| `FlowSuiteListener.kt` | `FlowSuiteListener`: `FlowListener` plus `onSuiteStarted` and `onSuiteFinished` |
| `FlowSuiteResult.kt` | `FlowSuiteResult`: one `FlowResult` for each flow, `Executed` or `NotRun`, and `allPassed` |

## The import rule

**The runner knows nothing about a flow format, a command or a device.** Its main sources import only `kotlin.*`, `java.*`, `kotlinx.coroutines.*`, the module's own package, `maestro.flowexecutor.contract.*`, and the two libraries it reads YAML and logs with (`com.fasterxml.jackson.*`, `org.slf4j.*`). So it works the same with any executor, and a second executor will implement the same contract without the runner changing.

The module depends on `:maestro-flow-executor` only. The contract shares that module with the executors, so the compiler does not keep the runner away from them. `ImportRulesTest` in `src/test/kotlin/architecture/` does: it reads the import lines of every file under `src/main/kotlin`, and fails for one that is not on the list. Three more tests keep the rule honest, as in `maestro-flow-executor`: every file declares the package its folder says, every Kotlin file is under `src/main/kotlin`, and the main sources hold no Java file. The rule reads `import` lines with comments taken out. A name written out in full in the code, with no import, is not seen.

Do not add `:maestro-orchestra`, `:maestro-orchestra-models` or `:maestro-client` to this module's dependencies, at test scope either. The tests use two small executors of their own (below).

## Selection

`workspace.loadFlowSuite(config, executor, within)` is four steps: find the flow files, read each one with `executor.readFlow`, filter by tags, order. Only `name` and `tags` are used from each read.

**It selects as `WorkspaceExecutionPlanner.plan` (in `maestro-orchestra`) does,** with the same error messages. That planner stays where it is for its other callers, so the two have to keep agreeing. The tests here are that planner's test cases, with copies of its fixtures in `src/test/resources/workspaces/`. What is reproduced, odd parts included:

- `within` is the planner's set of paths: files, directories or both. When it is exactly one file, that file is the suite: it is not checked against anything, and globs, tags and order are not applied.
- Otherwise a file in `within` is taken whatever the globs say, as long as it is a flow file, and tags and order apply to it. Directories are searched at every depth, and the globs are matched relative to each directory in `within`. A glob that starts with `!` takes flows out.
- A flow file is a `.yaml` or `.yml` file that is not the file the config was read from (`FlowSuiteConfig.file`, which `fromFile` sets), is not named `config`, and is not shaped like a workspace config (one YAML document whose top-level keys are all workspace config keys). A config built in code has no file, so nothing is left out by path for it.
- **A flow found twice runs twice.** That happens for a file in `within` that is also inside a directory in `within`, and for a flow inside two directories in `within` when one holds the other. The candidates keep their duplicates, in the order found: the files in `within` first, then each directory's. Each file is read once. Tags keep or drop every listing of a flow together. A flow listed twice is in `otherFlows` twice, unless the execution order names it: then it is in `orderedFlows` once and in `otherFlows` not at all. The same path given twice in `within` counts once, as the planner's paths are a set.
- Every flow that passes the globs is read before tags select, so a flow that does not load fails the call even if its tags would not have selected it. A flow the globs leave out is never read.
- A flow is kept when it has one of the include tags, or there are none, and none of the exclude tags.
- An execution order names flows by `FlowInfo.name`. `flowsToRunInOrder` keeps the planner's rules for a name that matches no flow, which are not what one would guess. Its KDoc lists them.

**What differs, on purpose:**

- **Every flow that does not load is reported, in one `InvalidFlowsException`.** The planner stops at the first.
- A path in `within` that is outside the workspace root is an error. The planner has no root. The check is lexical: it compares absolute paths with `.` and `..` taken out, and does not follow symbolic links, the same way `FlowFile.id` is worked out. A link inside the root that leads out of it passes here, and is the executor's to reject, which compares by real path.
- The flow files come back as `FlowFile`s, which name the root.
- The runner does not check that an `addMedia` file exists. A missing file is one of the problems `readFlow` reports.
- The client does two things the planner did itself: it chooses the config (`FlowSuiteConfig.fromFile(...)` or `FlowSuiteConfig()`), and it adds its own tags to the config's.

`FlowSuiteConfig.fromFile` reads `flows`, `includeTags`, `excludeTags` and `executionOrder` and ignores every other top-level key. It does not use `WorkspaceConfig`, but it binds those four keys the way the planner's reader does (`YamlCommandReader.readWorkspaceConfig`): private types in `FlowSuiteConfig.kt` mirror the types `WorkspaceConfig` gives them, and the mapper is set up the same, YAML with the Kotlin module. So a file that loads there loads here and means the same, odd parts included: a list may be one string, `continueOnFailure` takes `1`, `yes` and `'True'` as true, and one with no value or an empty one means "do not continue". `FlowSuiteConfigTest` has the table, whose values were taken from running that reader. **If `WorkspaceConfig`'s types for those keys change, or its reader's mapper does, change the mirror to match.**

One thing is written differently: where a list has an empty item, that reader leaves a null in the list, and `fromFile` gives the string `null`. It matches no flow either way, unless a flow has a tag or a name that is the string `null`.

`fromFile` accepts some files that reader rejects. A client that also reads `WorkspaceConfig` from the same file still gets that reader's error for them:

- A file whose other keys have the wrong shape, such as `platform: nonsense` or `testOutputDir: [a]`. The runner does not look at their values.
- A file whose document is written as null (`~`).

It rejects what that reader rejects for the four keys, such as `flows: 5`, a `flowsOrder` that is not a list, a key inside `executionOrder` other than its two, and a file that holds only comments.

**Keep in step by hand: `WORKSPACE_CONFIG_KEYS` in `Workspace.kt` and the properties of `WorkspaceConfig`** (`maestro-orchestra-models`, where the planner reads them as `WorkspaceConfig.KNOWN_KEYS`). The runner's list is a copy, because the runner cannot import that class, and no test compares the two. When a property is added to or removed from `WorkspaceConfig`, make the same change here. If the lists drift, the two selections disagree about which files are shaped like a config: a second config file that uses a key this list lacks is taken for a flow, and fails the load.

## Running

`FlowSuiteRunner.run(suite, executor, device, optionsFor, listeners)` executes the ordered flows first, in order, then the others. When an ordered flow ends with any verdict but `Passed` and `orderedFlowsContinueOnFailure` is false, the rest of the ordered flows are not run. The other flows run either way.

- **Options per flow.** The runner calls `optionsFor(flowFile)` once for each execution, just before it, because each execution needs its own output folder. It does not ask for a flow it does not run. A flow that is in the suite twice is executed twice, so it is asked for twice and has two entries in the result: the caller has to give the two executions different folders.
- **Events.** Listeners get `SuiteStarted`, then every event of every execution, unchanged, then `SuiteFinished`. The listeners are passed to the executor as they are, so the executor's own listener rules apply to its events. For its two events the runner follows the same rules: awaited in order, and a listener that throws is logged and changes nothing, whatever it throws, an `Error` included.
- **The result** has one entry for each flow, in suite order. `allPassed` is true when every flow was executed and passed.
- **Cancelling.** The caller cancels the coroutine. The execution in flight ends as cancelled, the flows after it are `NotRun` and no options are asked for them, `SuiteFinished` is sent from `withContext(NonCancellable)`, and the cancellation is rethrown. The runner checks for a cancel itself: after `SuiteStarted`, before it asks for a flow's options, before it executes the flow, after the last flow, and after `SuiteFinished`. So an executor that never notices a cancel does not keep the suite going.
- **An executor that throws** breaks the contract. The runner logs it, gives the flow the verdict `Errored` with an `InternalError`, and goes on. It sends no event in the executor's place, so listeners get no `FlowFinished` for that flow.
- **`SuiteFinished` is the suite's final word on every flow.** An entry's verdict and failure are what `execute` returned. A listener that needs one entry for each flow reads them there, not from `FlowFinished` events: a flow that was not run has none, and neither does one whose executor threw.
- No retries, no parallel flows, no sharding, no time limits.

## Tests

```bash
./gradlew :maestro-flow-runner:test :maestro-flow-runner:detekt
```

| Test | What it covers |
|---|---|
| `LoadFlowSuiteTest` | The cases of `WorkspaceExecutionPlannerTest`, under the same names, and the selection errors of the planner's error fixtures (`e000` to `e004`, `e024`) with their messages |
| `ExecutionOrderTest` | The cases of `ExecutionOrderPlannerTest`, once through `loadFlowSuite` and once against `order` |
| `FilterByTagsTest` | The tag cases against `filterByTags`, with maps built by hand |
| `WorkspaceTest` | `configFile`, `within`, the one-file rule, globs, flow ids, flows found twice, the config's own file, flows that do not load |
| `FlowSuiteConfigTest` | Defaults, `withCallerTags`, and `fromFile`: the table of what a file means to the planner's reader, what both reject, and what only that reader rejects |
| `FlowSuiteRunnerTest` | Order, stopping, events, options, listeners that throw, the result, a cancel at each point of a run, an executor that throws |
| `architecture/ImportRulesTest` | The import rule and its three companions |

Two executors live in the tests. `FlowReadingExecutor` reads a flow file's name and tags and executes nothing: it is what the selection tests pass to `loadFlowSuite`, and a file with no `---` line is its flow that does not load. `ScriptedFlowExecutor` executes flows by a script and reads nothing: it is what the runner tests use. It never suspends unless a script says to, so it does not notice a cancel, which is what makes the cancel tests test the runner.
