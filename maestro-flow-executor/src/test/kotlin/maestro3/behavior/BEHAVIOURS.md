# Maestro 3 flow executor: the behaviour catalogue

Every rule the Maestro 3 flow executor is tested for, with the name of the case that pins it. The
catalogue is written before the code, and it is the spec: a rule is added here, with its failing
case, before anything makes the case pass. `CatalogueTest` holds this file and the test classes to
each other, in both directions.

How to read the table:

- **Rule** is the behaviour, in words.
- **Where it comes from** is one of these sources, and never the executor's own code:
  - `Design, <section>`: a section of the Maestro 3 flow executor design.
  - `Contract, <section>`: a section of the flow executor contract design.
  - `Syntax doc, <section>`: a section of "Maestro 3.0: behaviour and syntax".
  - `2.x, decided on purpose: <behaviour>`: something Maestro 2 does deliberately and Maestro 3
    keeps.
  - `Spike call: <what was decided>`: a decision made for the spike where the three documents
    say nothing or leave the point open. It is a call, so it is open to correction, and the cell
    says what was decided so nobody reads it as a rule one of the documents states.
    A cell that starts `Spike call, departing from <section>` is a call that goes against what
    that section says, for the spike only.
- **Test class** is the class's simple name. Every class is in a package under
  `maestro.flowexecutor.maestro3`, except `Maestro3ConformanceTest`, which is beside the contract's
  suite in `maestro.flowexecutor.conformance`.
- **Case** is the exact name of one `@Test` function, in backticks. A cell that starts with
  `generated:` is a family of cases a `@TestFactory` of that class produces. Its name is a
  pattern: the words after the last `<placeholder>` are how the name of every case in the family
  ends, and each case a factory produces has to end as exactly one such row says.

A message, of a load problem or of a failure, is held to the words its rule names and to no whole
sentence, and it is compared ignoring case and backticks. The syntax doc writes "a Point has no
timeout" and "timeout takes a number", and an executor that says exactly that is right.

Three things many cases hold that no document gives, each one spike call, marked on the rows of the
cases that are about it:

- **A step's description.** The design leaves how a description is rendered to the builder. The
  forms held are `tapOn "<text>"`, `inputText "<text>"`, `launchApp <app id>`, `runFlow <file>`,
  `runFlow (inline)`, `runScript <file>`, `takeScreenshot <name>`, `repeat <n> times`,
  `repeat while` and `retry up to <n> times`. A value that is one script is written as the script,
  with no quotes round it, where the description is as written: `inputText ${NAME}`. A case that is
  not about a description still compares it, because a step is told from another by it.
- **A failure's code**, where the contract's list has one code for a whole type. The design leaves
  the exact codes to the builder. The codes held are `element_not_found`, `element_blocked`,
  `element_still_visible`, `screen_unreadable`, `app_launch_failed`, `command_unsupported`,
  `device_transport_failed`, `value_invalid`, `artifact_name_invalid`, `app_id_missing`,
  `script_api_not_built`, `option_not_built`, `script_proxy_unusable` and `teardown_timed_out`.
- **A flow file with no header**, saved or unsaved, is the list of commands alone, with no `---`
  line. Every case that writes a subflow as a bare list rests on it, the conformance subclass's
  included.

A test name cannot hold `.` or `:`, so a case says `maestro platform` for `maestro.platform`,
`Java type` for `Java.type`, and so on.

The contract's conformance suite is listed, as the cases `Maestro3ConformanceTest` takes from it:
they are the contract's rules, executed on this executor with its own flow for each of the suite's
scenarios. The suite's own files, the tests of the scripted executor and the architecture tests
are not behaviour cases of this executor and are not listed.

The spike builds the commands and keys the design's "The spike" table names. Anything else in the
3.0 syntax (`assertNotVisible`, `clearState` on `launchApp`, `repeat` on `tapOn`, a selector's
relations such as `below` and `childOf`, its `index`, `enabled` and `selected`, and so on) has no
case of its own here: it is covered by the two "not built yet" load cases until it is built.

Two env orders, both on purpose. At the top level, the env given from outside wins over the
flow's own `env` (`external env wins over the flow's env`). In a subflow it is the other way
round: the file's own `env` is applied on top of the `env` its `runFlow` passes (`a subflow's own
env is applied on top of runFlow's env`). The first is the design's rule for the starting scope.
The second is a spike call that follows what 2.x's code does.

| Rule | Where it comes from | Test class | Case |
|---|---|---|---|
| A number field takes a number, and text that reads as a number | Syntax doc, Types | ConversionTableTest | `a number is taken from a number or from text that is a number` |
| A number field refuses text that is not a number, a boolean, undefined and null | Syntax doc, Types | ConversionTableTest | `a number is refused from text that is not one, a boolean, undefined and null` |
| A whole-number field refuses a fraction | Syntax doc, Types | ConversionTableTest | `a whole number refuses a fraction` |
| A whole-number field refuses a negative number: `maxRetries` and `times` are 0 or more | Spike call: `maxRetries` and `times` are whole numbers, 0 or more. The syntax doc says only "a whole number" | ConversionTableTest | `a whole number refuses a negative number` |
| A field in milliseconds refuses a negative number. The range is part of the type | Design, Evaluator | ConversionTableTest | `milliseconds refuse a negative number` |
| A boolean field takes a boolean, and the text `true` or `false` | Syntax doc, Types | ConversionTableTest | `a boolean is taken from a boolean or from the text true or false` |
| A boolean field refuses any other text, a number and undefined | Syntax doc, Types | ConversionTableTest | `a boolean is refused from other text, a number and undefined` |
| A text field takes text, and a number written the short way (`5`, not `5.0`) | Syntax doc, Types | ConversionTableTest | `text is taken from text or from a number, written without a trailing zero` |
| A text field refuses a boolean, undefined, null and a list. Nothing becomes the word "undefined" | Syntax doc, Types | ConversionTableTest | `text is refused from a boolean, undefined, null and a list` |
| A text field that must not be blank refuses blank text | Spike call: a blank app id does not fit its field | ConversionTableTest | `text that must not be blank refuses blank text` |
| A named value is accepted in any case | Syntax doc, Types | ConversionTableTest | `a named value is taken in any case` |
| A name that is not one of the field's names is refused, and the message lists the names | Syntax doc, Types | ConversionTableTest | `an unknown name is refused with a message that lists the names` |
| A point is a list of two percent strings | Syntax doc, Types | ConversionTableTest | `a point is taken from a list of two percent strings` |
| A point is not a comma-separated string, a percent over 100 or a list of three | Syntax doc, Types | ConversionTableTest | `a point is refused from a comma string, a percent out of range and a list of three` |
| A point of bare numbers is refused, and the message says to write `"50%"` | Syntax doc, Types | ConversionTableTest | `a point of bare numbers is refused with a message that says to write a percent` |
| The message for a value that does not fit names the key, what the key takes, and the script that gave nothing | Syntax doc, Types | ConversionTableTest | `the message for a bad value names the key, what it takes and the script that gave nothing` |
| A whole-number field refuses a number outside the range of an `Int`, from a script and from a literal. It is not capped | Spike call: a whole number over 2147483647 does not fit its field. The syntax doc says only "a whole number" | ConversionTableTest | `a whole number outside the range of an Int is refused` |
| A field in milliseconds refuses a fraction | Spike call: a time in milliseconds is a whole number. The syntax doc says `timeout` takes a number | ConversionTableTest | `milliseconds refuse a fraction` |
| A text field that must not be blank takes a number, as its text | Syntax doc, Types | ConversionTableTest | `text that must not be blank takes a number as its text` |
| The message for a script result of the wrong kind says what the script gave: a number, a boolean, text, a list, or nothing for undefined and null | Syntax doc, Types. Spike call: the words for each kind, and "nothing" for undefined and null alike. The syntax doc's examples write "gave nothing" and "gave undefined" | ConversionTableTest | `the message for a script result of the wrong kind says what the script gave` |
| Text is a number only as digits, with a minus before them and a decimal part after them: `1e3`, `+5`, `.5`, `5.`, hex and text with a space round it are refused | Spike call: what "text that is a plain number" means. The syntax doc gives one example, `"5000"` | ConversionTableTest | `text is a number only as digits, with a minus before and a decimal part after` |
| A percent is from 0 to 100, and a value outside that is refused | Design, Evaluator | ConversionTableTest | `a percent is from 0 to 100` |
| A number becomes text the way JavaScript prints it. A whole number has no decimal point and no exponent, so `5551234567` is typed as `5551234567`, and a fraction is the shortest text that reads back as the same number | Syntax doc, Types: "a number (written out as text)". Spike call: it is written as JavaScript's own `String(number)` writes it, so `${n}` and `${"" + n}` give the same text. That means an exponent from 1e21 up (`1e+21`) and below 1e-6 (`1e-7`), and plain digits everywhere between | ConversionTableTest | `a number becomes text the way JavaScript prints it` |
| The message for a script result its field refuses carries the reason the value type gave: less than 0, not a whole number, not a number, more than 2147483647, blank, not from 0% to 100% | Design, Evaluator: a range limit is part of the type, so it holds for a script's result. Spike call: the message ends with the type's own reason, so "`timeout` takes a number, and `${T}` gave a number" says why | ConversionTableTest | `the message for a refused script result carries the reason the value type gave` |
| The message for a literal its field refuses is built by the same function and carries the reason too | Design, Evaluator: one parser for a literal and a script's result | ConversionTableTest | `the message for a refused literal carries the reason too` |
| The starting env is base env, then the flow's `env`, then external env, each winning over the one before | Design, Scope and scripts | StartingScopeTest | `external wins over the flow's env, which wins over base` |
| A key that only base env sets is still there | Design, Scope and scripts | StartingScopeTest | `a key only in base survives` |
| `text:` is a pattern, ignoring case, over the shown text, the accessibility label and the placeholder, in device-core's own selector | Syntax doc, Elements and points, for the three sources. Spike call: every text key and `id` is a pattern, ignoring case, which is what 2.x does. The syntax doc does not restate it | ElementsTest | `text is a pattern over the shown text, the label and the placeholder, ignoring case` |
| `visibleText:`, `accessibilityLabel:` and `placeholder:` are each a pattern, ignoring case, over their own source | Syntax doc, Elements and points, for the sources. Spike call: every text key and `id` is a pattern, ignoring case, which is what 2.x does. The syntax doc does not restate it | ElementsTest | `visibleText, accessibilityLabel and placeholder are each a pattern over their own source` |
| `id:` is a pattern, ignoring case | Spike call: every text key and `id` is a pattern, ignoring case, which is what 2.x does. The syntax doc does not restate it | ElementsTest | `id is a pattern, ignoring case` |
| Several selector keys all have to match, and they are one flat list in device-core's selector | Syntax doc, Elements and points | ElementsTest | `several keys have to match together, as one flat list` |
| `text:` beside another key is its three sources, any one of which may match, together with that key | Syntax doc, Elements and points | ElementsTest | `text beside another key is the three sources, together with that key` |
| A selector with no key cannot be built | Syntax doc, Elements and points | ElementsTest | `a selector with no key is refused` |
| An element waits for its selector to be still, up to 5000 ms unless it is given another wait | Syntax doc, Elements and points | ElementsTest | `an element waits up to 5000 ms for its selector to be still, unless told otherwise` |
| An element that need not be stable waits for its selector to be visible | Syntax doc, Elements and points | ElementsTest | `an element that need not be stable waits for its selector to be visible` |
| A point's two percentages are the fraction of the way across the screen and of the way down | Syntax doc, Elements and points | ElementsTest | `a point is a percentage of the way across and a percentage of the way down` |
| Every field of a command is an `Expr`, holds `Expr`s, or is a file fixed when the flow loads | Design, Evaluator | CommandFieldsTest | `every field of a command is an Expr, holds Exprs, or is a file fixed at load` |
| A command declares its keys, one for every `Expr` field it has, and one for every map of `Expr`s it has, such as `env` | Design, Loader | CommandFieldsTest | `every Expr field of every command has a declared key` |
| `assertVisible` has no `repeat` | Syntax doc, Elements and points | LoadTest | `assertVisible has no repeat` |
| A point has no `timeout` | Syntax doc, Elements and points | LoadTest | `a point takes no timeout` |
| A point written as `"50%,50%"` is an error that says to write `["50%", "50%"]` | Syntax doc, Types | LoadTest | `the string form of a point is rejected` |
| A point written as `[50, 50]` is an error that says to write `"50%"` | Syntax doc, Types | LoadTest | `a point of bare numbers says to write a percent` |
| `inputText` types into the focused field and takes no element | Syntax doc, inputText | LoadTest | `inputText takes no element keys` |
| `timeout` takes a number, checked when the flow loads | Syntax doc, Types | LoadTest | `timeout takes a number` |
| `times` takes a whole number, checked when the flow loads | Spike call: `maxRetries` and `times` are whole numbers, 0 or more. The syntax doc says `times` takes a number | LoadTest | `times takes a whole number` |
| `maxRetries` takes a whole number, checked when the flow loads | Syntax doc, Types | LoadTest | `maxRetries takes a whole number` |
| `optional` takes `true` or `false`; `yes` is not a boolean | Syntax doc, Types | LoadTest | `optional takes true or false` |
| In a field that is not text, a script is the whole value: `${S}000` is an error that says to write `${S * 1000}` | Syntax doc, Types | LoadTest | `a script must be the whole value of a field that is not text` |
| `tapOn` with no element and no point is an error | Syntax doc, Types | LoadTest | `tapOn needs an element or a point` |
| A selector needs one of `text`, `visibleText`, `accessibilityLabel`, `placeholder`, `id` | Syntax doc, Elements and points | LoadTest | `a selector needs one of the five keys` |
| A key no decoder claims is an error that lists the keys the command takes | Design, Loader | LoadTest | `an unknown key lists the keys the command takes` |
| A header key no decoder claims is an error that lists the keys the header takes | Design, Loader | LoadTest | `an unknown header key lists the keys the header takes` |
| A key 3.0 removed (`retryTapIfNoChange`, `waitToSettleTimeoutMs`, `delay`) is an error that says what to use | Syntax doc, Elements and points | LoadTest | `a removed key says what to use` |
| `extendedWaitUntil` is an error that says to use `assertVisible` with a `timeout` | Syntax doc, assertVisible, assertNotVisible, extendedWaitUntil, wait | LoadTest | `a removed command says what to use` |
| A 3.0 command the spike has not built, such as `assertNotVisible` or `swipe`, is an error that says it is not built yet. It is never ignored | Spike call: a 3.0 command outside the design's "The spike" table is a load error that says "not built yet" | LoadTest | `a command the spike has not built says so` |
| A command that is in no version of the syntax is an unknown command | Design, Loader | LoadTest | `a command nobody knows is unknown` |
| A 3.0 key the spike has not built is an error that says it is not built yet. It is never ignored. Examples: `clearState` on `launchApp`, `repeat` on `tapOn`, `file` on `retry`, and on a selector the relations (`below`, `childOf` and the rest), `index`, `enabled` and `selected` | Spike call: a 3.0 key outside the design's "The spike" table is a load error that says "not built yet" | LoadTest | `a key the spike has not built says so` |
| A file path is read when the flow loads, so it cannot be a script | Syntax doc, Types | LoadTest | `a file path cannot be a script` |
| Each `${...}` is syntax-checked when the flow loads, so a JS typo is a load diagnostic that names the script: one that is a whole value, one inside text, and one in a condition | Design, Loader | LoadTest | `a JS typo is a load diagnostic` |
| A literal is read by the parser the conversion table uses, so a range holds for a literal too: a point over 100% or under 0%, and a negative `timeout`, do not load | Design, Evaluator | LoadTest | `a literal out of its range is a load problem` |
| `times: -1` and `maxRetries: -1` do not load | Spike call: `maxRetries` and `times` are whole numbers, 0 or more. The syntax doc says only "a whole number" | LoadTest | `times and maxRetries below zero are load problems` |
| Every problem is reported in one pass, each with its file and line | Design, Loader | LoadTest | `every problem is reported in one pass, each with its file and line` |
| A subflow file that is not there is a problem at the `runFlow` line | Design, Loader | LoadTest | `a missing subflow is a problem at the runFlow line` |
| A problem inside a subflow names the subflow's file | Design, Loader | LoadTest | `a problem in a subflow names the subflow's file` |
| Flows that execute each other in a cycle are a problem | Design, Loader | LoadTest | `a runFlow cycle is a problem` |
| A subflow path that lands outside the workspace root is rejected | Design, Files | LoadTest | `a subflow outside the workspace root is rejected` |
| A subflow reached through a link inside the workspace that points outside it is rejected | Design, Files | LoadTest | `a subflow reached through a link that points outside is rejected` |
| A script file that is not there is a problem at the `runScript` line | Design, Loader | LoadTest | `a missing script is a problem at the runScript line` |
| A script path that lands outside the workspace root is rejected when the flow loads | Design, Files | LoadTest | `a script outside the workspace root is rejected` |
| A script reached through a link inside the workspace that points outside it is rejected when the flow loads | Design, Files | LoadTest | `a script reached through a link that points outside is rejected` |
| A flow file that is itself outside the workspace root does not load, and is reported like any other flow that does not | Contract, Flow file | LoadTest | `a flow file outside the workspace root does not load` |
| YAML that does not parse is one problem, at the position the reader gives | Design, Loader | LoadTest | `malformed YAML is one problem at the reader's position` |
| `appId` is required in a saved flow; unsaved text may leave it out. A flow with no header is a bare list of commands, with no `---` line | Design, Header and env. Spike call: a flow file with no header, saved or unsaved, is written as the command list alone, with no `---` line. Spike call: the code `app_id_missing`. The design leaves the exact codes to the builder | LoadTest | `a saved flow with no appId does not load, and unsaved text does` |
| `appId` is the app the flow tests, so a file used only as a subflow needs none. The subflow in the case has no header: it is a bare list of commands | Spike call: `appId` is the top-level flow's; a file used as a subflow needs none, and its own does not change the app under test. Spike call: a flow file with no header, saved or unsaved, is written as the command list alone, with no `---` line, and the subflow in the case is one | LoadTest | `a file used only as a subflow needs no appId` |
| A bare string is an element by text, and a bare array is a point | Syntax doc, Shorthand. Spike call: the description `tapOn "<text>"`. The design leaves how a description is rendered to the builder | LoadTest | `shorthand, a string is an element by text and an array is a point` |
| A bare value is the command's main argument: the text for `inputText`, the app id for `launchApp`, the file for `runFlow` | Syntax doc, Shorthand. Spike call: the descriptions `inputText "<text>"`, `launchApp <app id>` and `runFlow <file>`. The design leaves how a description is rendered to the builder | LoadTest | `shorthand, a bare value is the command's main argument` |
| `repeat` and `retry` have no shorthand: a bare value is an error | Syntax doc, Shorthand | LoadTest | `repeat and retry have no shorthand` |
| `repeat` with neither `times` nor `while` is an error | Syntax doc, Types | LoadTest | `repeat needs times or while` |
| `runFlow` with neither a file nor `commands` is an error | Syntax doc, Types | LoadTest | `runFlow with neither a file nor commands is rejected` |
| `runFlow` with both a file and `commands` is an error | Spike call: `runFlow` takes a file or inline `commands`, never both | LoadTest | `runFlow with a file and commands is rejected` |
| `label` is removed: it is an error that says to use `description` | Spike call: `label` is rejected. The syntax doc lists it as removed, and its open decision D4 proposes keeping it as an alias | LoadTest | `label is removed and the error says to use description` |
| `readFlow` gives `onFlowStart`, `commands` and `onFlowComplete`, with `subcommands` for `repeat`, `retry` and an inline `runFlow`, and `subflow` for a `runFlow` of a file | Contract, readFlow | ReadFlowTest | `readFlow gives the three lists, subcommands and subflow` |
| A command id is a JSON Pointer built from the command's position | Contract, Command ids and step ids | ReadFlowTest | `command ids are JSON pointers by position` |
| A flow with no `name` is named after its file, without the extension | Contract, readFlow | ReadFlowTest | `name falls back to the file name` |
| `tags` are reported as the header gives them | Contract, readFlow | ReadFlowTest | `tags are reported as written` |
| A command reports its file, its first line and its last line | Contract, readFlow | ReadFlowTest | `a command reports its file and its first and last line` |
| `files` is every file the flow depends on, its subflows' files included. The flow is not one of its own `files`; the case compares the other files and does not look for the flow's | Contract, readFlow. Spike call: a flow is not a file it depends on. The contract does not say | ReadFlowTest | `files lists every file the flow depends on, its subflows' included` |
| A command's description from `readFlow` is as written, with nothing evaluated | Contract, readFlow. Spike call: a value that is one script is written in the description as the script, with no quotes round it: `inputText ${NAME}` | ReadFlowTest | `a description as written keeps its script unevaluated` |
| When a `FlowFile` has text, the text is used in place of the file, and the path need not exist | Contract, Flow file | ReadFlowTest | `text is used in place of the file, and the path need not exist` |
| A reference in unsaved text is found from the text's path, like any other flow's | Contract, Flow file | ReadFlowTest | `a reference in unsaved text resolves from its path` |
| `appId` is reported as written, `${...}` included | Contract, readFlow | ReadFlowTest | `appId is reported as written` |
| `properties` is empty, because the 3.0 format has none | Contract, readFlow | ReadFlowTest | `properties is empty` |
| `FlowInfo.warnings` is empty for a flow with nothing to mention | Contract, readFlow | ReadFlowTest | `a flow with nothing to mention has no warnings` |
| Reading the same text twice gives the same command ids, with no state shared between calls | Contract, readFlow | ReadFlowTest | `readFlow gives the same ids each time` |
| A relative path resolves from the file that mentions it | Design, Files | WorkspaceFilesTest | `a relative path resolves from the file that mentions it` |
| A path that climbs out of the workspace root is rejected | Design, Files | WorkspaceFilesTest | `a path that climbs out of the root is rejected` |
| Paths are compared by real path, so a link inside the root that points outside it is rejected | Design, Files | WorkspaceFilesTest | `a symbolic link inside the root that points outside is rejected` |
| An absolute path is accepted if it lands inside the root | Design, Files | WorkspaceFilesTest | `an absolute path inside the root is accepted` |
| The root is resolved through links too, before the comparison | Design, Files | WorkspaceFilesTest | `a root that is itself a link is compared by real path` |
| A file that is not there is reported as missing, not as outside the root | Design, Files | WorkspaceFilesTest | `a file that is not there is reported as missing, not as outside the root` |
| The one read function gives nothing for a path outside the root. The check cannot be switched off | Design, Files | WorkspaceFilesTest | `a read outside the root gives nothing` |
| The loader reads through the path's own filesystem, so `readFlow` gives a flow, its subflow and its script from an in-memory one | Design, Loader | LoaderInMemoryTest | `the loader reads through the path's own filesystem` |
| Every command class has a key declaration, which the generated checks run over | Design, Tests | GeneratedCommandChecksTest | `there is a spec for every command class` |
| Every place a command can hold a script accepts `${...}`: each `Expr` field, a condition's under `visible` and under `notVisible` each in turn, and a value of `env`. The flow loads, and executed with a script that gives text the key takes (`"2"`, `"true"`, `"A"`), no step ends `value_invalid` | Design, Tests | GeneratedCommandChecksTest | generated: `<command>.<key> accepts ${...}` |
| Every one of those places goes through the conversion table: a script that gives a value of the wrong kind (a number for a boolean, a boolean for anything else) fails the step as `value_invalid` and the device sees nothing | Design, Tests. Spike call: on `runFlow`, `repeat` and `retry` every key is evaluated before the body executes, `optional` included, so a wrong `optional` fails the step with nothing inside it executed. The design's sketch applies `optional` after the body | GeneratedCommandChecksTest | generated: `<command>.<key> goes through the conversion table` |
| Every command rejects a key it does not declare | Design, Tests | GeneratedCommandChecksTest | generated: `<command> rejects an unknown key` |
| The evidence types and the local failure codes have a golden file; a change to them fails the build | Design, Tests | StepEvidenceSchemaTest | `the local evidence types match the golden file` |
| Evidence is plain data: a type has its constructor's properties and nothing else | Design, Evidence | StepEvidenceSchemaTest | `an evidence type has no property outside its primary constructor and declares no function` |
| A flow whose steps all pass is `Passed`, with no failure | Design, Failures. Spike call: the description of a `launchApp`, `launchApp <app id>`, and of a `tapOn` by text, `tapOn "<text>"`. The design leaves how a description is rendered to the builder | StepsAndVerdictTest | `a flow of passing steps passes` |
| A failed step fails the flow, and the commands after it do not execute | Design, Interpreter | StepsAndVerdictTest | `a failed step fails the flow and stops the commands after it` |
| `FlowStarted` is the first event of a flow that loads, and `FlowFinished` is the last | Contract, Events and listeners | StepsAndVerdictTest | `FlowStarted is the first event and FlowFinished the last` |
| `FlowStarted` carries the name the flow's header gives, and the flow's tags | Contract, Events and listeners | StepsAndVerdictTest | `FlowStarted carries the flow's name and tags` |
| Every event carries the flow id | Contract, Events and listeners | StepsAndVerdictTest | `every event carries the flow id` |
| `StepStarted` carries the command's id, name, file and line, so a listener does not need `readFlow` | Contract, Events and listeners | StepsAndVerdictTest | `a step carries its command's id, file and line` |
| An element a command acts on waits up to 5000 ms, and for the element to be stable, unless the flow says otherwise | Syntax doc, Elements and points | StepsAndVerdictTest | `an element waits up to 5000 ms and for stability by default` |
| `stable: false` on an element reaches the step | Syntax doc, Elements and points | StepsAndVerdictTest | `stable false reaches the step` |
| An element a command asserts has the same defaults: it waits up to 5000 ms, and for the element to be stable | Spike call: an asserted element defaults to `stable: true`. The syntax doc leaves this open (its decision D16) | StepsAndVerdictTest | `an asserted element waits up to 5000 ms and for stability by default` |
| `text:` matches the shown text, the accessibility label or the placeholder | Syntax doc, Elements and points, for the three sources. Spike call: every text key and `id` is a pattern, ignoring case, which is what 2.x does. The syntax doc does not restate it | StepsAndVerdictTest | `text matches the shown text, the accessibility label or the placeholder` |
| `visibleText:`, `accessibilityLabel:` and `placeholder:` each match their own one of those, and nothing else | Syntax doc, Elements and points, for the sources. Spike call: every text key and `id` is a pattern, ignoring case, which is what 2.x does. The syntax doc does not restate it | StepsAndVerdictTest | `visibleText, accessibilityLabel and placeholder each match their own source only` |
| `description` on a command is the step's description | Syntax doc, description, on every command | StepsAndVerdictTest | `a command's description key is the step's description` |
| A step id starts at 0 and goes up by one with each step | Contract, Command ids and step ids | StepsAndVerdictTest | `step ids count up from zero` |
| A throw nobody expected is an `InternalError` on the step, and the flow is `Errored` | Design, Failures | StepsAndVerdictTest | `an unexpected throw is an internal error and the flow is Errored` |
| A `DeviceUnavailable` failure gives the verdict `Errored` | Design, Failures | StepsAndVerdictTest | `an unavailable device gives Errored` |
| The failure on `StepFinished` is the failure in the step's outcome | Contract, Events and listeners | StepsAndVerdictTest | `the step outcome and the event's failure agree` |
| `optional` turns an expectation failure into a warning, and the flow goes on | Design, Failures | OptionalTest | `optional turns a missing element into a warning` |
| The `StepFinished` of a `Warned` step carries the failure it absorbed, in `failure` and in the outcome | Contract, Events and listeners | OptionalTest | `a warned step's event carries the failure it absorbed` |
| `optional` does not absorb a `ScriptFailed` | Design, Failures | OptionalTest | `optional does not absorb a script failure` |
| A crash is a hard failure: `optional` does not absorb it | Design, Failures | OptionalTest | `optional does not absorb a crash` |
| `optional` does not absorb a `DeviceUnavailable` | Design, Failures | OptionalTest | `optional does not absorb an unavailable device` |
| `optional` does not absorb a command the platform does not support | Design, Failures | OptionalTest | `optional does not absorb an unsupported command` |
| `optional` does not absorb an `InternalError` | Design, Failures | OptionalTest | `optional does not absorb an internal error` |
| `optional` works on `inputText`: typing that fails warns | Syntax doc, inputText | OptionalTest | `optional on inputText warns when typing fails` |
| A warned step does not fail the list it is in, and the list goes on | Design, Interpreter | OptionalTest | `a warned step does not stop the list it is in` |
| `optional` is an `Expr` like any other field, so a script can set it | Design, Evaluator | OptionalTest | `optional from a script` |
| A `${...}` in a number field reaches the step as a number | Syntax doc, Types | ExprTest | `a timeout from a script reaches the step as a number` |
| A variable nobody set gives nothing, and a number field fails the step saying which key and which script | Syntax doc, Types. Spike call: the code `value_invalid`. The design leaves the exact codes to the builder, for a value that does not fit its field | ExprTest | `an unset variable gives nothing, and a number field says so` |
| A variable nobody set is undefined and not an error, so a script can give it a default | 2.x, decided on purpose: an undeclared variable in a script is `undefined` | ExprTest | `an unset variable can be defaulted` |
| A property that is not there gives undefined, which a text field refuses: nothing is typed | Syntax doc, Types | ExprTest | `a missing property types nothing` |
| A script that gives `null`, or an object, gives a text field nothing it takes: the step fails `value_invalid` and nothing is typed, the word `null` and `[object Object]` included | Syntax doc, Types | ExprTest | `a script that gives null or an object types nothing` |
| A script that throws is a `ScriptFailed` with the code `script_threw`, and the device sees nothing | Design, Failures | ExprTest | `a script that throws is a script failure` |
| When evaluation fails, `StepStarted` has the description as written and `StepFinished` follows at once | Design, The contract. Spike call: a value that is one script is written in the description as the script, with no quotes round it: `inputText ${missing.name}` | ExprTest | `an evaluation failure starts the step as written and finishes it at once` |
| `StepStarted` is sent after evaluation, with the values filled into the description | Design, The contract | ExprTest | `a step's description has its values filled in` |
| A number is accepted where text is wanted | Syntax doc, Types | ExprTest | `a number is accepted where text is wanted` |
| Text that reads as a number is accepted where a number is wanted | Syntax doc, Types | ExprTest | `text that is a number is accepted where a number is wanted` |
| A script can give a point | Syntax doc, Types | ExprTest | `a point from a script` |
| A script can give a selector key | Syntax doc, Types | ExprTest | `a selector key from a script` |
| The flow's `appId` is evaluated at flow start, and `FlowStarted` carries the evaluated value | Design, Evaluator | ExprTest | `FlowStarted carries the evaluated app id` |
| A `launchApp` that names no app launches the flow's app | Design, Evaluator | LaunchAppTest | `launchApp with no app launches the flow's app` |
| `launchApp` can name another app | Syntax doc, launchApp, clearState, clearKeychain, setPermissions | LaunchAppTest | `launchApp can name another app` |
| Unsaved text that names no app takes it from the execution's options. The text is a bare list of commands, with no header and no `---` line | Design, Header and env. Spike call: a flow file with no header, saved or unsaved, is written as the command list alone, with no `---` line | LaunchAppTest | `a flow that names no app takes it from the options` |
| The app in the options is for a flow that names none: a flow's own `appId` wins over it | Contract, execute | LaunchAppTest | `the flow's own app wins over the one in the options` |
| A flow with no app in the text or the options is `FlowInvalid`, before any step. `FlowStarted` does not fire, as for a flow that does not load; `FlowFinished` does | Design, Header and env. Spike call: `FlowStarted` does not fire when the flow has no app, as for a flow that does not load; the contract withholds it only for a flow that does not load. Spike call: the code `app_id_missing`. The design leaves the exact codes to the builder | LaunchAppTest | `a flow with no app anywhere fails before the first step` |
| An `appId` that evaluates to blank is `FlowInvalid`: a result, a manifest and `FlowFinished`, not a throw. `FlowStarted` does not fire, as for a flow that does not load | Spike call: a blank app id is `FlowInvalid`, and an app id that cannot be evaluated is treated like a flow that does not load. It has the code `value_invalid` | LaunchAppTest | `a blank app id is the flow's mistake, not a crash of the executor` |
| A launch that fails is an `ExpectationFailed`, which `optional` absorbs | 2.x, decided on purpose: a launch that fails, such as a wrong app id, is the flow's failure and not infrastructure | LaunchAppTest | `a failed launch is an expectation failure that optional absorbs` |
| External env wins over the flow's `env`. In a subflow the order is the other way round, on purpose (see the note above the table) | Design, Scope and scripts | EnvTest | `external env wins over the flow's env` |
| The flow's `env` is used when nothing external sets the key | Design, Scope and scripts | EnvTest | `the flow's env is used when nothing external sets it` |
| A value in the flow's `env` is evaluated, and can read external env | 2.x, decided on purpose: a flow's `env` values are evaluated against the env given from outside | EnvTest | `the flow's env can read external env` |
| `MAESTRO_FILENAME` is the flow file's name without its extension | 2.x, decided on purpose: `MAESTRO_FILENAME` is set for every flow | EnvTest | `MAESTRO_FILENAME is set` |
| The executor reads nothing from the process: what is not passed in is not set | Design, Behaviour dropped or changed from 2.x | EnvTest | `the executor adds nothing else from the process` |
| `runFlow` of a file gets a step, and the file's commands are steps under it, with ids through `subflow` | Contract, Command ids and step ids. Spike call: the description of a `runFlow` of a file, `runFlow <file>`, with the path as the flow writes it. The design leaves how a description is rendered to the builder | RunFlowTest | `runFlow of a file executes its commands under the runFlow step` |
| An inline `runFlow` gets a step, and its commands are steps under it, with ids through `subcommands`. The step's description is `runFlow (inline)` | Contract, Command ids and step ids. Spike call: the description of an inline `runFlow`, which the design leaves to the builder | RunFlowTest | `inline runFlow executes its commands under the runFlow step` |
| A `runFlow` whose `when` is false is `Skipped`, and nothing inside it executes | Syntax doc, Conditions | RunFlowTest | `runFlow whose condition is false is skipped` |
| A `visible` condition looks once: no wait, no stability | Syntax doc, Conditions. Spike call: a condition's look does not wait for the element to be stable, with a `timeout` or without. The syntax doc says nothing of stability in a condition | RunFlowTest | `a visible condition looks once` |
| A `visible` condition with a `timeout` waits up to that long | Syntax doc, Conditions. Spike call: a condition's look does not wait for the element to be stable, with a `timeout` or without. The syntax doc says nothing of stability in a condition | RunFlowTest | `a visible condition with a timeout waits that long` |
| A `notVisible` condition asks whether the element is absent: its commands execute when it is, and the `runFlow` is `Skipped` when the element is still there | Syntax doc, Conditions | RunFlowTest | `a notVisible condition asks for absence` |
| A `notVisible` condition with a `timeout` waits up to that long for the element to go away, and is false when it has not | Syntax doc, Conditions | RunFlowTest | `a notVisible condition with a timeout waits that long for absence` |
| A `true` condition is a boolean `Expr` like any other | Design, Evaluator | RunFlowTest | `a true condition takes a boolean` |
| A `true` condition that gets undefined fails the command; it does not quietly mean false | Syntax doc, Types | RunFlowTest | `a true condition fails on undefined` |
| A condition is part of its command, not a step of its own | Spike call: a condition is part of its command and gets no step of its own | RunFlowTest | `a condition is not a step` |
| A condition asked of a device that is gone fails its command as `DeviceUnavailable`, and the flow is `Errored`. It does not mean false | Spike call: a condition is false when its look is an `ExpectationFailed`, and fails its command on any other failure | RunFlowTest | `a condition asked of an unavailable device fails the command as DeviceUnavailable` |
| A condition whose look could not read the screen is false, like an element that is not there: device-core's "unavailable" outcome is an `ExpectationFailed` | Spike call: a condition is false when its look is an `ExpectationFailed`, and fails its command on any other failure | RunFlowTest | `a condition whose look cannot read the screen is false` |
| `runFlow` with `env` makes a child scope, which is gone when it returns | Design, Scope and scripts | RunFlowTest | `runFlow env is visible inside and gone after` |
| `env` on a flow or on an inline `runFlow` is not a command: it adds no step, and the command ids after it are the same as without it | Contract, Command ids and step ids | RunFlowTest | `env adds no step and shifts no command id` |
| In a subflow, the file's own header `env` is applied on top of `runFlow`'s `env`, and can read it. This is the other way round from the top level, on purpose (see the note above the table) | Spike call: follows 2.x as read from its code, not run to confirm. The design leaves the order to the builder | RunFlowTest | `a subflow's own env is applied on top of runFlow's env` |
| A `runFlow` step whose child failed is `Failed` with the child's failure, and the commands after it do not execute | Contract, Outcomes, failures and verdicts | RunFlowTest | `a failed step in a subflow fails the runFlow step with the child's failure` |
| A subflow used twice gives two sets of command ids, one under each `runFlow` | Contract, Command ids and step ids | RunFlowTest | `a subflow used twice gives two sets of command ids` |
| The app under test is the top-level flow's; a subflow's own `appId` does not change it | Spike call: `appId` is the top-level flow's; a file used as a subflow needs none, and its own does not change the app under test | RunFlowTest | `a subflow's own appId does not change the app under test` |
| `optional` on `runFlow` absorbs an expectation failure inside it: the child stays `Failed`, the `runFlow` step is `Warned` | Design, Failures | RunFlowTest | `optional on runFlow absorbs an expectation failure inside it` |
| `output` set by a script is read by a later command. The `runScript` step's description is `runScript <file>`, with the path as the flow writes it | Design, Scope and scripts. Spike call: the description of a `runScript`, which the design leaves to the builder | RunScriptTest | `runScript sets output that a later command reads` |
| `output` is one object for the whole execution, subflows included | Design, Scope and scripts | RunScriptTest | `output is shared by the whole execution, subflows included` |
| `runScript` with `env` gives it to the script and to nothing after it | Design, Scope and scripts | RunScriptTest | `runScript env is visible to the script only` |
| What a script prints with `console.log` is `consoleOutput` on the step's `StepFinished` | Design, The contract | RunScriptTest | `what a script prints arrives on the step's consoleOutput` |
| What a script written in a value of a device command prints is `consoleOutput` on that step, and on no other | Design, The contract | RunScriptTest | `what a script in a value prints arrives on that step's consoleOutput` |
| A script file that throws fails its step as `ScriptFailed`, `script_threw`, and the flow is `Failed` | Design, Failures | RunScriptTest | `a script that throws fails the step as script_threw` |
| `runScript` takes `when`; a false condition skips it and the script is not executed | Syntax doc, Conditions | RunScriptTest | `runScript with a false condition is skipped` |
| The flow's `appId` is evaluated once, at flow start; a later change to what it read does not change the app | Design, Evaluator | RunScriptTest | `the flow's app id is evaluated once, at flow start` |
| `maestro.platform` in a script is the device's platform | Design, Scope and scripts | RunScriptTest | `maestro platform is the device's platform` |
| `maestro.copiedText` is there, and is null until something is copied. Nothing in the spike copies | Spike call: `maestro.copiedText` is a member that is null until something is copied, where 2.x leaves it unset | RunScriptTest | `maestro copiedText is there and null until something is copied` |
| `faker` is not built yet, and a script that uses it fails its step saying so | Spike call: `faker` and `relativePoint` are left out of the spike, and fail saying so | RunScriptTest | `faker is not built yet and says so` |
| A file a script uploads resolves from the script's folder | Design, Scope and scripts | RunScriptTest | `a script's upload resolves from the script's folder` |
| A file an inline `${...}` uploads resolves from the flow file's folder | Design, Scope and scripts | RunScriptTest | `an inline script's upload resolves from the flow's folder` |
| A file an inline `${...}` uploads inside a subflow resolves from the subflow file's folder, not from the folder of the flow that runs it | Design, Scope and scripts | RunScriptTest | `an inline script's upload inside a subflow resolves from the subflow's folder` |
| An upload through a link that points outside the workspace fails the step as `ScriptFailed`, and nothing is sent, where the same upload through a link that points inside the workspace is sent. The case holds the failure to its type, `ScriptFailed`, and to no code: none is chosen yet | Design, Scope and scripts | RunScriptTest | `an upload through a link that points outside the workspace fails the script` |
| An upload by a path that climbs out of the workspace (`../../x.txt`) fails the step as `ScriptFailed`, and nothing is sent, where a path that climbs and stays inside (`../data.txt`) is sent. The failure is held to its type and to no code | Design, Scope and scripts | RunScriptTest | `an upload by a path that climbs out of the workspace fails the script` |
| `repeat` gets one step, and its body gives one step per pass, all with the same command id | Contract, Events and listeners. Spike call: the description of a `repeat` with `times`, `repeat <n> times`. The design leaves how a description is rendered to the builder | RepeatTest | `repeat times executes the body that many times, one step per pass` |
| `repeat` with `while` stops when the condition turns false, and passes | Syntax doc, Conditions. Spike call: the description of a `repeat` with `while` alone, `repeat while`. The design leaves how a description is rendered to the builder | RepeatTest | `repeat while stops when the condition turns false` |
| `repeat` with both `times` and `while` ends at whichever comes first: the count is reached or the condition turns false | Spike call: both keys combine, which is what 2.x does. The syntax doc does not say | RepeatTest | `times and while together end the loop at whichever comes first` |
| A failed step inside `repeat` fails the `repeat` step with the same failure, and the loop stops | Contract, Outcomes, failures and verdicts | RepeatTest | `a failure inside repeat fails the repeat step and stops` |
| `times` is evaluated once, when the loop starts; the body cannot change it | 2.x, decided on purpose: `times` is read once, before the first pass | RepeatTest | `times is evaluated once on entry` |
| `repeat` zero times passes and executes nothing: an empty list is `Passed` | Design, Interpreter | RepeatTest | `repeat zero times passes and executes nothing` |
| `retry` executes its body again after an expectation failure, every command of it from the first and not the failed command alone, and passes when an attempt passes | Design, Failures. Spike call: the description of a `retry`, `retry up to <n> times`. The design leaves how a description is rendered to the builder | RetryTest | `retry executes the body again after an expectation failure` |
| The step that failed in an attempt stays `Failed`; the `retry` step takes the last attempt's outcome | Spike call: the contract leaves a retried attempt's outcomes open; the failing step stays `Failed` and the `retry` step takes the last attempt's outcome | RetryTest | `a failed attempt's step stays Failed and the retry step takes the last attempt's outcome` |
| `retry` gives up after `maxRetries` more attempts, and is `Failed` with the last failure | Contract, Outcomes, failures and verdicts | RetryTest | `retry gives up after maxRetries with the last failure` |
| A crash is a hard failure: `retry` does not retry it | Design, Behaviour dropped or changed from 2.x | RetryTest | `retry does not retry a crash` |
| `retry` does not retry a command the platform does not support | Design, Behaviour dropped or changed from 2.x | RetryTest | `retry does not retry an unsupported command` |
| `retry` does not retry a `ScriptFailed` | Design, Failures | RetryTest | `retry does not retry a script failure` |
| `retry` does not retry a `DeviceUnavailable` | Design, Failures | RetryTest | `retry does not retry an unavailable device` |
| `retry` does not retry an `InternalError` | Design, Failures | RetryTest | `retry does not retry an internal error` |
| `maxRetries: 0` executes the body once | Spike call: `maxRetries` and `times` are whole numbers, 0 or more | RetryTest | `retry zero times executes the body once` |
| `onFlowStart` executes before the commands, and `onFlowComplete` after them | Design, Interpreter | HooksTest | `onFlowStart executes before the commands and onFlowComplete after` |
| When `onFlowStart` fails the commands are skipped, `onFlowComplete` still executes, and the flow's failure is the hook's | Design, Interpreter | HooksTest | `a failed onFlowStart skips the commands and onFlowComplete still executes` |
| `onFlowComplete` executes after a command failed | Design, Interpreter | HooksTest | `onFlowComplete executes after a failed command` |
| A failed `onFlowComplete` fails a flow whose commands passed | Design, Interpreter | HooksTest | `a failed onFlowComplete fails a flow whose commands passed` |
| With more than one failure, the first in lifecycle order is the flow's: when `onFlowStart` fails and `onFlowComplete` fails, it is `onFlowStart`'s | Design, Failures | HooksTest | `the first failure in lifecycle order decides` |
| A hook failed only if a step in it failed; a skipped or warned step does not fail it. The hook in the case holds one of each | Design, Interpreter | HooksTest | `a skipped or warned step does not fail a hook` |
| A hook gets no step, and a top-level hook's commands have no parent | Contract, Command ids and step ids | HooksTest | `a hook gets no step and its commands have no parent` |
| A hook command's id in the events is the id `readFlow` gives that command | Contract, Command ids and step ids | HooksTest | `hook command ids are the ones readFlow gives` |
| A subflow's hooks execute around its commands, with the `runFlow` step as their parent | Design, Interpreter | HooksTest | `a subflow's hooks execute around its commands, under the runFlow step` |
| A subflow's `onFlowComplete` executes when one of its commands failed | Design, Interpreter | HooksTest | `a subflow's onFlowComplete executes when its command fails` |
| The lifecycle is the same for a subflow: when its `onFlowStart` fails its commands are skipped, and its `onFlowComplete` still executes | Design, Interpreter | HooksTest | `a subflow's failed onFlowStart skips its commands and its onFlowComplete still executes` |
| Every command id in an execution's events is the id of a command in `readFlow`'s result, on the line the step reports | Contract, readFlow | HooksTest | `readFlow and execute give a command the same id` |
| `lines` executes the top-level commands whose first line is in the range, with hooks off | Design, Interpreter | LinesTest | `lines executes the top-level commands that start in the range, with hooks off` |
| `lines` counts lines of the text, when the `FlowFile` has text | Contract, execute | LinesTest | `lines refers to the text when text is set` |
| A command is included by its first line only | Contract, execute | LinesTest | `a command that starts before the range and ends inside it is not included` |
| A crash during a step fails the flow as `AppCrashed`, and the commands after it do not execute | Design, Failures | CrashAndCancelTest | `a crash during a step fails the flow as app_crashed` |
| A crash found by the check after the flow becomes the flow's failure, and carries the step failure it explains | Design, Failures | CrashAndCancelTest | `a crash found after the flow explains the step failure` |
| A crash found by the check fails a flow whose steps all passed | Design, Failures | CrashAndCancelTest | `a crash with no failed step still fails the flow` |
| The crash check is the top-level flow's only. In a flow with a subflow that names another app, it asks once, about the top-level flow's app, after `onFlowComplete` and after stopping what was left open | Design, Interpreter | CrashAndCancelTest | `the crash check asks once, about the top-level flow's app, after onFlowComplete` |
| Every teardown stage runs whatever failed before it: what the flow left open is stopped after a failure too | Design, Interpreter | CrashAndCancelTest | `what the flow left open is stopped after a failure too` |
| The script engine is closed at the end of an execution whose step failed. Closed means at least once: closing twice is safe, and the case does not count further | Design, Interpreter. Spike call: "closed" is read as at least once | CrashAndCancelTest | `the script engine is closed after a failure` |
| The script engine is closed at the end of an execution the caller cancelled. Closed means at least once: closing twice is safe, and the case does not count further | Design, Interpreter. Spike call: "closed" is read as at least once | CrashAndCancelTest | `the script engine is closed after a cancel` |
| On a cancel every open step finishes `Failed` with a `Cancelled` failure, `FlowFinished` fires with `Cancelled`, and `execute` rethrows | Contract, Events and listeners | CrashAndCancelTest | `cancel finishes every open step as cancelled and execute rethrows` |
| An `optional` step in flight at a cancel finishes `Failed` with `Cancelled`, not `Warned`: `optional` absorbs an expectation that failed, and a cancel is not one | Design, Failures | CrashAndCancelTest | `an optional step in flight at a cancel is cancelled, not warned` |
| No step starts after a cancel, so `onFlowComplete` does not execute | Contract, Events and listeners | CrashAndCancelTest | `after a cancel onFlowComplete does not execute and no step starts` |
| After a cancel the other teardown stages still run, and the manifest is written | Design, Interpreter | CrashAndCancelTest | `after a cancel the rest of teardown runs and the manifest is written` |
| A cancel stops a script that would never return. The cancel comes from a server the script calls, so the script is running when it lands | Design, Interpreter | CrashAndCancelTest | `a cancel stops a script that never returns` |
| `onFlowComplete` is capped. A hook cut off at its cap fails its step with an `InternalError`, `teardown_timed_out`, and the flow is `Errored`. It is not the caller's cancel: `execute` does not rethrow, and teardown goes on | Spike call: a teardown cap that is hit is an `InternalError` with the code `teardown_timed_out`, and the verdict is `Errored` | CrashAndCancelTest | `a hook cut off at its cap is an InternalError, not a cancel` |
| `execute` rethrows only the caller's cancel. A timeout thrown inside a device call is an unexpected throw | Design, The contract | CrashAndCancelTest | `a timeout thrown by the device is not a cancel` |
| The crash check is capped: one that hangs is cut off, the flow is `Errored` with an `InternalError`, `teardown_timed_out`, and a manifest is still written | Spike call: a teardown cap that is hit is an `InternalError` with the code `teardown_timed_out`, and the verdict is `Errored` | CrashAndCancelTest | `a crash check that hangs is cut off at its cap` |
| Stopping what the flow left open is capped: a stop that hangs is cut off, and the crash check still happens | Spike call: a teardown cap that is hit is an `InternalError` with the code `teardown_timed_out`, and the verdict is `Errored` | CrashAndCancelTest | `stopping what the flow left open is capped` |
| After a cancel the caps still hold: a `stopOpen` that hangs is cut off, the crash check and the manifest follow, and the verdict stays `Cancelled` | Design, Interpreter | CrashAndCancelTest | `stopping what the flow left open is capped after a cancel too` |
| Closing the script engine is capped: a close that hangs is cut off, and the manifest is still written | Spike call: a teardown cap that is hit is an `InternalError` with the code `teardown_timed_out`, and the verdict is `Errored` | CrashAndCancelTest | `closing the script engine is capped` |
| Finishing the artifacts is capped: when something the artifact writer does before the manifest hangs, it is cut off, the manifest is written all the same and is the result's `artifacts`, and `FlowFinished` still fires | Contract, Artifacts, for the manifest that always exists. Spike call: a teardown cap that is hit is an `InternalError` with the code `teardown_timed_out`, and the verdict is `Errored` | CrashAndCancelTest | `finishing the artifacts is capped` |
| The first failure in lifecycle order decides, so a cap hit in teardown does not replace an earlier failure | Design, Failures | CrashAndCancelTest | `a cap that is hit does not hide an earlier failure` |
| `execute` never throws: a throw where no step is open still gives a result, a manifest and `FlowFinished` | Design, Failures | CrashAndCancelTest | `a throw where no step is open still gives a result, a manifest and FlowFinished` |
| A cancel decides the verdict over a crash: a cancelled flow whose app also crashed is `Cancelled` | Design, Failures | CrashAndCancelTest | `a cancel decides the verdict over a crash` |
| A cancel decides the verdict over a failure that came before it: a step failed, the cancel landed later while an `onFlowComplete` step was in flight, and the flow is `Cancelled` | Design, Failures | CrashAndCancelTest | `a cancel decides the verdict over a failure that came before it` |
| A cancel decides the verdict over a crash that came before it: a step ended `AppCrashed`, the cancel landed later, and the flow is `Cancelled` | Design, Failures | CrashAndCancelTest | `a cancel decides the verdict over a crash that came before it` |
| A crash decides the verdict over a step failure: the flow's failure is the `AppCrashed` | Design, Failures | CrashAndCancelTest | `a crash decides the verdict over a step failure` |
| With no cancel and no crash, the first of two failures in lifecycle order decides the verdict: a command's failure, before `onFlowComplete`'s | Design, Failures | CrashAndCancelTest | `the first of two failures decides the verdict` |
| `takeScreenshot` writes its file into the bundle and announces it with its step's id, before `FlowFinished`. The step's description is `takeScreenshot <name>` | Design, Artifacts. Spike call: the description of a `takeScreenshot`, which the design leaves to the builder | ArtifactsTest | `takeScreenshot writes its file and announces it with the step id` |
| A command gives a name, not a path. A name that lands outside the command's own folder fails the step as `FlowInvalid`, `artifact_name_invalid`, and nothing is written outside the output directory | Design, Files. Spike call: the code `artifact_name_invalid`. The design leaves the exact codes to the builder | ArtifactsTest | `a takeScreenshot name that leaves its folder fails the step` |
| No client can answer "continue": a failed `takeScreenshot` fails the flow unless it is `optional`. In its long form, which is where `optional` is written, `takeScreenshot` names its file with the key `name` | Design, Behaviour dropped or changed from 2.x. Spike call: the long form's key is `name`. The syntax doc does not mention the command, and the design says a command gives the artifact writer a name and cannot build a path, which a key called `path` would suggest it can | ArtifactsTest | `a failed takeScreenshot fails the flow unless it is optional` |
| `manifest.json` is always written: after a pass, a failure, a cancel, and for a flow that does not load | Design, Artifacts | ArtifactsTest | `the manifest is written after a pass, a failure, a cancel and a flow that does not load` |
| The result's `artifacts` is the manifest that was written | Design, Artifacts | ArtifactsTest | `the result's artifacts is the manifest on disk` |
| `manifest.json` names the published schema in `$schema` | Contract, Artifacts | ArtifactsTest | `the manifest names the published schema` |
| Every file in the output directory is listed in the manifest, and every entry exists | Contract, Artifacts | ArtifactsTest | `every file in the output directory is listed` |
| The workspace is read-only: an execution leaves it unchanged | Design, Files | ArtifactsTest | `the workspace is never written to` |
| There is no step record: no `commands.json` is written, and nothing in its place | Design, Artifacts | ArtifactsTest | `no commands json is written` |
| A flow that does not load gives `FlowFinished` with a `FlowInvalid` that carries the diagnostics, and no `FlowStarted` | Contract, execute | ArtifactsTest | `a flow that does not load sends FlowFinished and no FlowStarted` |
| Every listed file is announced before `FlowFinished`, the Maestro log included | Contract, Events and listeners | ArtifactsTest | `the log is listed and announced before FlowFinished` |
| A failed step gets a screenshot and a hierarchy, each announced with the step's id. The files are `screenshots/step-000.png` and `screen-hierarchy/step-000.json`, named for the step's id in three digits | Contract, Events and listeners. Spike call: step files are named `step-` and the step id in three digits. The contract leaves the names to each executor | ListenersTest | `a failed step gets a screenshot and a hierarchy` |
| A warned step gets a screenshot | Contract, Events and listeners | ListenersTest | `a warned step gets a screenshot` |
| The `runFlow`, `repeat` and `retry` steps around a failed step each get their own screenshot; the case has one of each around the failed step. This holds around a failed `runScript` too: the step around it touches the device, so it gets one, and the `runScript` step does not. That is meant | Contract, Artifacts | ListenersTest | `the steps around a failed step get their own` |
| A cancelled step gets no screenshot, and none is tried | Contract, Events and listeners | ListenersTest | `a cancelled step gets none` |
| Evidence capture does not try when the failure is `DeviceUnavailable` | Design, Listeners | ListenersTest | `no capture is tried when the device is unavailable` |
| When a capture fails, the step's outcome is reported as it was and nothing is listed | Contract, Events and listeners | ListenersTest | `a capture that fails leaves the outcome reported and nothing listed` |
| A shipped listener's device calls are capped: a capture that hangs is cut off and the verdict is unchanged | Design, Listeners | ListenersTest | `a capture that hangs is cut off` |
| A step that never touches the device gets no screenshot: a failed `runScript` tries none for itself. A `runFlow`, `repeat` or `retry` step around it still gets its own. That is meant | Contract, Events and listeners | ListenersTest | `a failed runScript step gets no screenshot` |
| With `screenshotEveryStep`, a screenshot is taken before every step, and one at the end: the device is asked for the screen before it is asked to do each step. It is a screenshot and no hierarchy. The files are `screenshots/step-00N-before.png` for step N and `screenshots/final.png` | Design, Listeners. Spike call: what is captured before a step is a screenshot only, and a hierarchy comes only with a failed or warned step. The design says a screenshot; the contract's "What is captured when" lists both kinds on the row. Spike call: the names `step-00N-before.png` and `final.png`. The contract leaves the names to each executor | ListenersTest | `screenshotEveryStep captures before every step and at the end` |
| With `screenshotEveryStep`, a failed step has both: its screenshot from before, and the screenshot and hierarchy of its failure | Contract, execute ("a failed or warned step's screenshot is tried whatever this is"). Spike call: the option adds the screenshot from before and takes nothing away | ListenersTest | `with screenshotEveryStep a failed step has its screenshot from before and the one of its failure` |
| A Maestro log is always written, for a flow that does not load too | Design, Artifacts | ListenersTest | `the Maestro log is always written` |
| The Maestro log is written, and is in the manifest, after a failed flow and after a cancelled one | Contract, Artifacts | ListenersTest | `the Maestro log is written after a failure and after a cancel` |
| A listener that throws does not change the verdict, and the listeners after it still get the event | Contract, Events and listeners | ListenersTest | `a listener that throws does not change the verdict and later listeners still get the event` |
| Each listener call is awaited before the executor moves on | Contract, Events and listeners | ListenersTest | `each listener call is awaited before the executor moves on` |
| The caller's listeners are called in the order given | Design, Listeners | ListenersTest | `the caller's listeners are called in the order given` |
| The executor builds one list: the shipped listeners the options choose, then the caller's. So a shipped listener has handled an event before any of the caller's sees it: when a caller's listener is given a failed step's `StepFinished`, the device has already been asked for the screen. The order in which the `ArtifactWritten` for that screenshot and the `StepFinished` reach the caller is not held | Design, Listeners | ListenersTest | `the shipped listeners are called before the caller's` |
| Structured evidence says which element was chosen, as plain data; a flag that could not be measured is null | Design, Evidence | ListenersTest | `step evidence reaches a listener that asks for it` |
| The step trace is built from events: one JSON line per step, with the chosen element | Design, The spike, for a trace built from events. Spike call: the line's fields. They are `stepIndex`, `backendId`, `command.type`, `verdict` (`PASS` or `FAIL` here), `chosenElement` as the bounds with `centerX` and `centerY` at the tap point, and `error` as the failure's code and message. Neither document gives a format | ListenersTest | `the step trace has one line per step, with the chosen element` |
| The spike ships no flow recording. Asking for one is the caller's mistake, and ends the execution before the first step. No step starts, the failure is an `InternalError` with the code `option_not_built`, the verdict is `Errored`, `FlowFinished` is sent and the manifest is written. Whether `FlowStarted` fired is not held | Spike call, departing from Contract, execute: the contract says both executors support every option; the spike ships no flow recording and no device log capture, and asking for either is an `InternalError` before the first step. The code is `option_not_built` | OptionsTest | `recordScreen is not built and ends the execution before the first step` |
| The spike ships no device log capture. Asking for it ends the execution the same way, with the same things held | Spike call, departing from Contract, execute: the contract says both executors support every option; the spike ships no flow recording and no device log capture, and asking for either is an `InternalError` before the first step. The code is `option_not_built` | OptionsTest | `captureDeviceLogs is not built and ends the execution before the first step` |
| A proxy URI the engine cannot use (no port, an unsupported scheme, a path, a user and password) ends the execution before the first step. No step starts, the failure is an `InternalError` with the code `script_proxy_unusable`, the verdict is `Errored`, `FlowFinished` is sent and the manifest is written. Whether `FlowStarted` fired is not held | Design, Scope and scripts. Spike call: a URI with a user and a password is refused too. The design's list does not have it; the contract says credentials should not go in the URI. Spike call: the code `script_proxy_unusable` | OptionsTest | `an unusable script proxy ends the execution before the first step` |
| A proxy URI with an `http` scheme, a host and a port is accepted | Design, Scope and scripts | OptionsTest | `a usable proxy is accepted` |
| A proxy URI with an `https` scheme, a host and a port is accepted | Design, Scope and scripts | OptionsTest | `an https proxy is accepted` |
| A script cannot look up a Java class | Design, Scope and scripts | SandboxTest | `Java type fails` |
| A script cannot load another script | Design, Scope and scripts | SandboxTest | `load fails` |
| A script cannot load a module | Design, Scope and scripts | SandboxTest | `require fails` |
| A script cannot read a file. The case tries `read` and `readbuffer`, the two functions GraalJS has for it | Design, Scope and scripts | SandboxTest | `reading a file fails` |
| A script cannot read the process env | Design, Scope and scripts | SandboxTest | `process env is not readable` |
| A script cannot read a system property | Design, Scope and scripts | SandboxTest | `a system property is not readable` |
| The engine exposes only the listed methods: a host object's class is not reachable from a script, through `http`, `maestro`, `console`, `output` or `json` | Design, Scope and scripts | SandboxTest | `a host object's class is not reachable` |
| The sandbox does not stop plain JS | Design, Scope and scripts | SandboxTest | `a plain expression still evaluates` |
| `http.get` gives the response's status, body and headers. A header's name is in lower case, and `ok` is there beside `status`, as in 2.x | 2.x, decided on purpose: the script `http` API | HttpApiTest | `get returns status, body and headers` |
| `http.post` sends the body and headers it is given | 2.x, decided on purpose: the script `http` API | HttpApiTest | `post sends a body and headers` |
| `http.put`, `http.delete` and `http.request` reach the server with their method | 2.x, decided on purpose: the script `http` API | HttpApiTest | `put, delete and request reach the server with their method` |
| `json` parses a response body | 2.x, decided on purpose: the script `json` function | HttpApiTest | `json parses a body` |
| An `http` call that got no response is a `ScriptFailed` with the code `script_http_unreachable` | Design, Failures | HttpApiTest | `a request that gets no response is script_http_unreachable` |
| Script HTTP goes through the proxy when the caller gives one | Design, Scope and scripts | HttpApiTest | `requests go through the proxy when one is given` |
| The engine does not open an uploaded file; it sends what the read function it was given returns | Design, Scope and scripts | HttpApiTest | `a file upload sends what the read function gives` |
| An upload the read function refuses fails the script. The case holds the failure to its type and to no code: none is chosen yet | Design, Scope and scripts | HttpApiTest | `an upload the read function refuses fails the script` |
| A variable nobody declared is `undefined`, not an error | 2.x, decided on purpose: an undeclared variable in a script is `undefined` | ScriptValuesTest | `an undeclared variable is undefined` |
| The engine holds no variable state: each evaluation is given its env, which is gone on the next | Design, Scope and scripts | ScriptValuesTest | `env is visible as variables and gone on the next call` |
| `output` is one object that lasts for the execution | Design, Scope and scripts | ScriptValuesTest | `output survives from one call to the next` |
| What a script prints with `console.log` comes back with that evaluation | Design, The contract | ScriptValuesTest | `console log is returned with the call` |
| `faker` is not built yet, and says so with its own code | Spike call: `faker` and `relativePoint` are left out of the spike, and fail saying so | ScriptValuesTest | `faker says it is not built` |
| `relativePoint` is not built yet, and says so with its own code | Spike call: `faker` and `relativePoint` are left out of the spike, and fail saying so | ScriptValuesTest | `relativePoint says it is not built` |
| A tap on an element is one device-core tap on that element | Design, Device adapter | DeviceCoreAdapterTest | `a tap on an element` |
| A tap at a point is one device-core tap at that point | Design, Device adapter | DeviceCoreAdapterTest | `a tap at a point` |
| An assertion waits in device-core for the element; the adapter does no waiting of its own | Design, Device adapter | DeviceCoreAdapterTest | `an assertion waits for the element` |
| The look a `notVisible` condition asks for waits in device-core for the element to be absent | Design, Device adapter | DeviceCoreAdapterTest | `an absence check waits for absence` |
| Typing goes to device-core's keyboard | Design, Device adapter | DeviceCoreAdapterTest | `typing goes to the keyboard` |
| A launch is one device-core launch and nothing else | Design, Device adapter | DeviceCoreAdapterTest | `a launch` |
| A screenshot step gives the picture back as bytes; the adapter writes no file | Design, Device adapter | DeviceCoreAdapterTest | `a screenshot comes back as bytes` |
| Capturing the screen for a listener never throws; what could not be captured is left out | Design, Listeners | DeviceCoreAdapterTest | `a capture of the screen that fails leaves that part out and does not throw` |
| A cancel while the screen is being captured is rethrown: "never throws" does not swallow it | Design, Interpreter | DeviceCoreAdapterTest | `a cancel while the screen is captured is rethrown` |
| The crash check gives an `AppCrashed`, with the platform's report as its detail | Design, Device adapter | DeviceCoreAdapterTest | `crash reports an AppCrashed with the platform's report as detail` |
| A crash check that could not be made, because device-core threw, gives null: it is not a crash, and the step keeps its own outcome | Spike call: a check that fails is not evidence of a crash. The design does not say | DeviceCoreAdapterTest | `a crash check that could not be made gives null` |
| A cancel during the crash check is rethrown: it is not a check that could not be made | Design, Interpreter | DeviceCoreAdapterTest | `a cancel during the crash check is rethrown` |
| Evidence carries the chosen element's bounds, the tap point and the flags; a flag device-core could not measure is null | Design, Evidence | DeviceCoreAdapterTest | `evidence carries the bounds, the tap point and the flags` |
| Evidence for an element that was not found says why, and says something else when an element matched and the wait ran out all the same than when nothing matched | Design, Evidence | DeviceCoreAdapterTest | `an absent element says why` |
| Evidence is absent for a step that has no element, such as typing or a launch | Design, Evidence | DeviceCoreAdapterTest | `a step with no element gives no evidence` |
| A cancel during a device call is rethrown, never turned into a failure | Design, Interpreter | DeviceCoreAdapterTest | `a cancel is rethrown, never turned into a failure` |
| An action that acted, or a state that was reached, is `Passed` | Design, Failures | OutcomeMappingTest | `an action that acted and a state that was reached are Passed` |
| An absent element, or a wait for presence that timed out, is `ExpectationFailed` | Design, Failures. Spike call: the code `element_not_found`. The design leaves the exact codes to the builder | OutcomeMappingTest | `an absent element or a wait for presence that timed out is ExpectationFailed, element not found` |
| A wait for absence that timed out is `ExpectationFailed`, with its own code, so a `notVisible` condition reads it as false | Design, Failures. Spike call: the code `element_still_visible`. The design leaves the exact codes to the builder | OutcomeMappingTest | `a wait for absence that timed out is ExpectationFailed, element still visible` |
| A blocked element is `ExpectationFailed`, with its own code | Design, Failures. Spike call: the code `element_blocked`. The design leaves the exact codes to the builder | OutcomeMappingTest | `a blocked element is ExpectationFailed, element blocked` |
| A screen that could not be read, or an injection that was unavailable, is `ExpectationFailed`, as in 2.x | Design, Failures. Spike call: the code `screen_unreadable`. The design leaves the exact codes to the builder | OutcomeMappingTest | `a screen that cannot be read or injected into is ExpectationFailed, screen unreadable` |
| A launch that failed is `ExpectationFailed`, so a wrong app id is not retried as infrastructure | Design, Failures. Spike call: the code `app_launch_failed`. The design leaves the exact codes to the builder | OutcomeMappingTest | `a launch that fails is ExpectationFailed, app launch failed` |
| A launch that failed because of the transport is `DeviceUnavailable`. device-core reports it as `DeviceEnvError.TransportFailure`, and that is what the case throws | Design, Failures. Spike call: the case throws `TransportFailure` from the launch. An `OperationFailed` cannot be built with a cause, so the design's "unless its cause is a transport failure" has no other form a test can make. Spike call: the code `device_transport_failed` | OutcomeMappingTest | `a launch that fails on the transport is DeviceUnavailable, device transport failed` |
| A crashed app and an unresponsive app are both `AppCrashed`, with different codes | Design, Failures | OutcomeMappingTest | `a crashed app and an unresponsive app are AppCrashed, with different codes` |
| "Not implemented" and "unsupported on this target" are `FlowInvalid` | Design, Failures. Spike call: the code `command_unsupported`. The design leaves the exact codes to the builder | OutcomeMappingTest | `a command the target does not support is FlowInvalid, command unsupported` |
| Any other environment error, or a lost connection, is `DeviceUnavailable`. The case uses an `OperationFailed` outside a launch and an `IOException` | Design, Failures | OutcomeMappingTest | `any other environment error or a lost connection is DeviceUnavailable` |
| A `DeviceEnvError.TransportFailure` from any device call, not only a launch, is `DeviceUnavailable` with the code `device_transport_failed` | Spike call: a transport failure has the one code wherever it happens. The design names it for a launch only | OutcomeMappingTest | `a transport failure in any device call is DeviceUnavailable, device transport failed` |
| The adapter turns into a failure only what device-core is known to throw. A throw nobody expected comes out of `perform` as thrown, for the step to make an `InternalError` of | Design, Failures | OutcomeMappingTest | `a throw nobody expected comes out of perform as thrown` |
| The catalogue lists no case that is not a test: every row names a test class and a `@Test` of it, or for a generated family a `@TestFactory` case that ends as the row says | Design, Behaviour first | CatalogueTest | `every case in the catalogue is a test` |
| Every test is a row of the catalogue, once: every `@Test` under the Maestro 3 tests and of the conformance subclass, and every case a `@TestFactory` produces | Design, Behaviour first | CatalogueTest | `every test is in the catalogue` |
| Every step that starts finishes once, and nothing finishes that did not start | Contract, Tests | Maestro3ConformanceTest | `steps pair up` |
| Step ids are 0, 1, 2 and so on, in the order the steps start | Contract, Command ids and step ids | Maestro3ConformanceTest | `step ids increase` |
| `FlowFinished` fires once and last in every scenario, and carries the result `execute` returns | Contract, Events and listeners | Maestro3ConformanceTest | `flow finished always fires` |
| After a cancel `FlowFinished` is still the last event, with the verdict `Cancelled` and a `Cancelled` failure | Contract, Events and listeners | Maestro3ConformanceTest | `flow finished fires after a cancel` |
| A flow that does not load sends no `FlowStarted` and one `FlowFinished`, `Failed` with a `FlowInvalid` that carries diagnostics | Contract, execute | Maestro3ConformanceTest | `a flow that does not load still finishes` |
| A listener that throws from every method does not change the verdict, and `execute` does not throw | Contract, Events and listeners | Maestro3ConformanceTest | `a throwing listener does not change the verdict` |
| `execute` returns a result for every execution that was not cancelled, and throws nothing | Contract, The contract | Maestro3ConformanceTest | `execute returns a result unless it is cancelled` |
| `execute` rethrows its caller's cancellation and returns no result | Contract, The contract | Maestro3ConformanceTest | `execute rethrows a cancellation` |
| A command id from `readFlow` points at its own command and is the same on a second read, and every step's command id points at a command of `readFlow` with the step's file and line | Contract, Command ids and step ids | Maestro3ConformanceTest | `command ids match between readFlow and execute` |
| A command inside a loop of three passes has three steps, all with its one command id | Contract, Command ids and step ids | Maestro3ConformanceTest | `a loop gives one step per pass with the command's id` |
| A subflow two commands run has two sets of command ids that share none, and steps are reported under each | Contract, Command ids and step ids | Maestro3ConformanceTest | `a subflow used twice gives two sets of command ids` |
| A step's parent is a step of the command its command is inside, and a top-level command's step has none | Contract, Command ids and step ids | Maestro3ConformanceTest | `a step's parent is a step of the command its command is inside` |
| A loop has a step of its own, and it is the parent of the steps of the command inside the loop | Contract, Command ids and step ids | Maestro3ConformanceTest | `a loop has a step, which is the parent of the steps inside it` |
| A command that runs a subflow has a step of its own, and it is the parent of the steps of the subflow's commands for that use | Contract, Command ids and step ids | Maestro3ConformanceTest | `a command that runs a subflow has a step, which is the parent of the subflow's steps` |
| In a flow of top-level commands only, no step has a parent | Contract, Command ids and step ids | Maestro3ConformanceTest | `a top-level step has no parent` |
| A step's parent is open when the step starts, and no step finishes while a step inside it is open | Contract, Command ids and step ids | Maestro3ConformanceTest | `a parent is a step that is still open` |
| `manifest.json` is in the output directory in every scenario, is the result's `artifacts`, and is there, with the same bytes, when `FlowFinished` arrives | Contract, Artifacts | Maestro3ConformanceTest | `the manifest is written and is the result's artifacts` |
| Every file in the output directory is listed in the manifest, every entry exists, and nothing listed is outside the directory | Contract, Artifacts | Maestro3ConformanceTest | `every file in the output directory is listed and every listed file exists` |
| The workspace is the same after an execution as before it, in every scenario | Contract, Artifacts | Maestro3ConformanceTest | `the workspace is unchanged` |
| Every file the manifest lists is announced by one `ArtifactWritten` before `FlowFinished`, and nothing else is announced | Contract, Events and listeners | Maestro3ConformanceTest | `every listed file is announced once before FlowFinished` |
| An `ArtifactWritten` that names a step names one that started, and its kind is the kind of the manifest entry that lists the file | Contract, Artifacts | Maestro3ConformanceTest | `an announcement names a step that started and the kind of its entry` |
| A failed step of a command that touches the device has a screenshot announced with its id | Contract, Events and listeners | Maestro3ConformanceTest | `a failed step has a screenshot` |
| After a step fails and nothing absorbs the failure, no other command of the flow's list starts | Contract, Outcomes, failures and verdicts | Maestro3ConformanceTest | `a failure stops the commands after it` |
| A flow that failed is `Failed` and carries a failure | Contract, Outcomes, failures and verdicts | Maestro3ConformanceTest | `a failed flow carries the failure that decided it` |
| A step that is open when the caller cancels finishes `Failed` with a `Cancelled` failure, and every step that started finishes | Contract, Events and listeners | Maestro3ConformanceTest | `a step that is open when the flow is cancelled finishes as cancelled` |
| Once a step has finished with a `Cancelled` failure, no step starts | Contract, Events and listeners | Maestro3ConformanceTest | `no step starts after a cancel` |
