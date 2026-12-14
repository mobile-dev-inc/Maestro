# The engine API

The `maestro` CLI (the "client") handles everything a user sees: the command line, terminal output,
reports, analytics and Maestro Cloud. An engine does the actual work with flows and devices: it reads
flows, finds devices, and runs flows on them.

This document describes what the client asks an engine to do. Any engine that implements it can be put
behind the client.

An engine has no command line of its own, and knows nothing about the cloud, analytics, reports or the
terminal. This API is the only way to use it. An engine also doesn't advertise what it supports: the client
keeps that list itself (see "Commands and options only some engines support").

## How the client and engine talk

An engine is a single program that serves this API and does nothing else. The client starts it as a child
process and talks to it over stdin and stdout, one JSON object per line:

    -> {"id": 1, "method": "screenshot", "params": {"device": "emulator-5554"}}
    <- {"id": 1, "result": {"image": "..."}}

    -> {"id": 2, "method": "screenshot", "params": {"device": "nope"}}
    <- {"id": 2, "error": {"message": "Failed to take screenshot: Device with id nope is not connected"}}

    -> {"id": 3, "method": "run", "params": {"device": "emulator-5554", "flow": "/flows/login.yaml", "env": {}}}
    <- {"event": "command", "request": 3, "data": {"id": "2", "status": "running"}}
    <- {"id": 3, "result": {"status": "passed", "duration_ms": 4210}}

The rules:

- **Responses can arrive in any order.** Each one carries the `id` of its request.
- **Events report progress.** While working on a request, the engine can send events. An event names its
  `request` and arrives before that request's response. An event that isn't about any request has no
  `request`.
- **Errors are messages for people.** An error's `message` is written for the person or agent who made the
  request, and the client shows it unchanged.
- **Paths are absolute.** Where a request uses a file name exactly as the user typed it, the request also
  says which folder that name is relative to.
- **stdout is for the API only.** Anything the engine prints for a person goes to stderr, which the client
  passes through to the terminal.
- **Devices stay connected.** The engine connects to a device the first time a request names it, and keeps
  the connection until the process exits.
- **Closing stdin stops the engine.** The engine then disconnects from its devices and exits.
- **Requests can't be cancelled.** To abandon a run, the client ends the engine process and starts a new
  one for whatever comes next.

The client may start the engine with `--logs <folder>`, a folder for the engine's log file, and with
`--verbose`, which also prints that log to stderr. The client may run several engines at once, for example
one per device when running flows in parallel.

## Methods

| Method         | What it does                                          |
|----------------|-------------------------------------------------------|
| `devices`      | Lists the available devices                           |
| `screenshot`   | Takes a picture of a device's screen                  |
| `hierarchy`    | Describes a device's screen as text                   |
| `plan`         | Works out which flows to run and in what order        |
| `check_syntax` | Checks flow files for syntax errors                   |
| `run`          | Runs one flow on one device                           |

Some inputs and outputs are deliberately left up to the engine:

- **`options`.** Every method that touches a device takes an `options` object. The client fills it with
  what the user asked for and the engine decides what each option means. This is also how an engine is
  told how to find and connect to a device. A device is connected using the `options` of the first request
  that names it.
- **Text that is shown as is.** Output such as the `check_syntax` report or the `hierarchy` text is printed
  or passed along by the client without being parsed, so each engine can format it its own way.

### `devices`

Takes `options`. Returns `devices`, in the order the engine finds them. Each device has:

| Field       | What it is                                                                     |
|-------------|--------------------------------------------------------------------------------|
| `device_id` | The ID other methods take as `device`                                          |
| `name`      | A human-readable name                                                          |
| `platform`  | `android`, `ios` or `web`                                                      |
| `type`      | `real`, `simulator`, `emulator` or `browser`                                   |
| `connected` | Whether it is running. A device that isn't has to be started first             |
| `model`     | The device model, using Maestro Cloud's names. Empty if unknown                |
| `os`        | The OS version, using Maestro Cloud's names. Empty if unknown                  |

### `screenshot`

Takes `device` and `options`. Returns `image`: the screen as a base64-encoded PNG or JPEG. The engine
chooses the format, and it can differ between devices.

### `hierarchy`

Takes `device` and `options`. Returns `hierarchy`: the screen's view hierarchy as text.

The client doesn't parse this text. `maestro hierarchy` prints it, and the MCP server passes it to the
agent. The format is up to the engine. If an engine supports more than one format, `options` selects it:
`maestro hierarchy` sends the user's choices there, and the MCP server sends none.

### `plan`

Works out which flows a selection contains and the order to run them in, without running anything.

| Param                          | What it is                                                              |
|--------------------------------|-------------------------------------------------------------------------|
| `flows`                        | Flow files, or folders containing them                                  |
| `config`                       | A workspace config file to use instead of the workspace's own           |
| `include_tags`, `exclude_tags` | Tag filters, applied to the flows in a folder                           |
| `env`                          | Variables passed to the flows                                           |
| `workspace`                    | `true` to also get what's needed to run the flows on another machine    |
| `app_id`                       | An app ID to check the flows against                                    |

Returns `groups`, in the order they should run. Each group has:

- `ordered`: whether its flows must run one after another in the given order. Flows in other groups can
  be spread across devices.
- `stop_on_failure`: whether to skip the remaining flows once one fails.
- `flows`: the flows, each with the fields below.

| Field        | What it is                                                              |
|--------------|-------------------------------------------------------------------------|
| `path`       | The flow file                                                           |
| `name`       | The flow's name: the one it declares, otherwise its file name           |
| `tags`       | Its tags, if it declares any                                            |
| `properties` | The report properties it declares, by name, if any                      |
| `url`        | Its start URL, if it is a web flow                                      |

If the workspace config asks for anything that affects a run, the response includes it:

- `output_dir`: where the config wants run output written, exactly as written in the config.
- `options`: engine-specific settings. The client sends them back with every `run` of these flows.

With `workspace`, the response also has a `workspace` object:

- `root`: the folder the flows are in.
- `files`: every file the flows need.
- `config`: a workspace config that selects the same flows wherever the files are copied to.
- `env`: the variables for the flows, including any the engine adds.

With `app_id`, flows written for a different app are an error.

`workspace` and `app_id` both require `flows` to be a single file or a single folder.

### `check_syntax`

| Param     | What it is                                                                         |
|-----------|------------------------------------------------------------------------------------|
| `files`   | The flow files, exactly as the user typed them. The report uses the same names     |
| `cwd`     | The folder those names are relative to                                             |
| `stdin`   | The text of a flow passed on stdin. `files` is then a single `-`                   |
| `options` | Engine-specific settings, such as the report format                                |

Returns `output`, the report ready to print, and `status`:

- `clean`: no problems.
- `problems`: at least one flow has problems.
- `unreadable`: a file could not be read.

The client prints `output` and picks its exit code from `status`.

### `run`

Runs one flow on one device. The client decides which flows to run, in what order and on which devices.
It makes one `run` request per flow and reports the results to the user.

| Param       | What it is                                                                           |
|-------------|--------------------------------------------------------------------------------------|
| `device`    | The device to run on                                                                 |
| `flow`      | The flow file                                                                        |
| `yaml`      | The flow as inline text, instead of a file. Exactly one of `flow` and `yaml` is set  |
| `env`       | Variables for the flow. The engine only adds ones about the run itself               |
| `artifacts` | A folder for the files the run produces. If omitted, the run writes none             |
| `recording` | A file to record the device's screen to while the flow runs                          |
| `options`   | Engine-specific settings: the user's, plus any that `plan` asked to get back         |

Returns `status` (`passed` or `failed`) and `duration_ms`. A failed flow also has an `error`:

| Field     | What it is                                                                       |
|-----------|----------------------------------------------------------------------------------|
| `message` | What went wrong, in a line or a few                                              |
| `command` | The `id` of the command that failed, if the failure was at a command             |
| `hint`    | Advice on fixing it, if the engine has any beyond the message                    |
| `detail`  | A fuller version of the error for the terminal, if it differs from the message   |

A flow that can't be parsed counts as a failed flow, the same as one whose command failed. The request
itself only returns an error when no flow could be run at all, for example when the device can't be
connected to.

**Recording.** With `recording`, the engine records the device's screen to that file as an MP4 with H.264
video, starting before the flow starts and stopping after it ends. The file is complete by the time the
response is sent. The response then includes a `recording` object with `started_at` (when recording began,
in milliseconds since 1970) and `duration_ms` (how long it lasted). A failed flow is still recorded. If the
recording can't be made, the request returns an error.

**Events.** While a flow runs, the engine sends three kinds of event.

`flow` is sent once, before anything runs. It has the flow's `name` and its `commands` as a tree. Each
command has:

| Field                     | What it is                                                                |
|---------------------------|---------------------------------------------------------------------------|
| `id`                      | The ID that `command` events refer to it by                               |
| `text`                    | A human-readable description                                              |
| `yaml`                    | The command as written in the flow file, if it came from a file           |
| `hidden`                  | `true` if it shouldn't be shown, such as the config step a flow starts with |
| `commands`                | Its child commands, if it runs others. An empty list if it has none       |
| `on_start`, `on_complete` | For a command that runs another flow: that flow's start and completion hooks |

The flow itself has `on_start` and `on_complete` next to its `commands` in the same way.

`command` is sent each time something about a command changes. It has the command's `id` and only the
fields that changed:

| Field         | What it is                                                                      |
|---------------|---------------------------------------------------------------------------------|
| `status`      | `pending`, `running`, `completed`, `failed`, `warned` or `skipped`. A command that runs again goes back to `pending` |
| `error`       | Why it failed                                                                   |
| `duration_ms` | How long it ran, once it has finished                                           |
| `text`        | Its description after its scripts are evaluated                                 |
| `runs`        | How many times it has run                                                       |
| `logs`        | What it logged                                                                  |
| `insight`     | A note about it, as a `level` and a `message`                                   |

An `insight` has the level `info` or `warning`. When one no longer applies, it is sent again with the level
`none`.

An engine may run extra commands that aren't in the flow, such as one that sets the flow's variables. The
`flow` event doesn't list them. The first `command` event for one includes its `text`, and `hidden` if it
shouldn't be shown. A client that only displays the flow's own commands can ignore any `id` it wasn't told
about.

`action` is sent when something is done to the screen, and again when it finishes, so a viewer can draw
it. It has a `type` and a `status` (`started`, `completed` or `failed`), plus:

- `tap`: its `point`.
- `swipe`: its `start`, `end` and `duration_ms`.
- `input_text`: its `text_length`.

Points are fractions of the screen: `x` and `y` from 0 to 1.

## Events that aren't about a request

`connected` is sent when the engine connects to a device. It has the device's `device_id`, `platform` and
`type`, with the same values `devices` returns.

## Optional methods

An engine doesn't have to implement these. The client knows which engines do and only calls them on those
(see "Commands and options only some engines support").

### `start_device`

Starts a device and responds once it is running.

| Param     | What it is                                                                           |
|-----------|--------------------------------------------------------------------------------------|
| `device`  | A device that `devices` lists as not connected                                       |
| `options` | Engine-specific settings. Without `device`, they describe the kind of device to start, and the engine creates one first if none matches |

Returns `device_id`, the ID other methods take as `device`.

Starting a device can need something that isn't installed, such as a system image. Installing it needs
the user's consent and a terminal, so the engine doesn't do it. Instead it starts nothing and returns
`missing`, with:

- `system_image`: what is needed.
- `install`: the command that installs it, as a list of arguments.

The client asks the user, runs the command in the terminal, and then sends the request again.

Progress messages while a device starts are for a person to read, so they go to stderr.

### `syntax`

Describes the flow syntax this engine runs, written for an AI agent that is about to write flows: how a
flow file is laid out, and each command with its arguments.

Takes no params. Returns `syntax`, the text. The client hands it to the agent as is, so it always matches
the engine that will run the flows.

### `query`

Finds the elements on a device's screen that match a search.

| Param     | What it is                                                         |
|-----------|--------------------------------------------------------------------|
| `device`  | The device's ID, from `devices`                                    |
| `text`    | A regular expression matched against an element's text             |
| `id`      | A regular expression matched against an element's ID               |
| `options` | Engine-specific settings, including how to connect to the device   |

At least one of `text` and `id` is required. If both are given, an element has to match both.

Returns `elements`, a list. The shape of an element is up to the engine: the client prints each one as
JSON.

## Which engine the client uses

More than one engine can be installed. Maestro 2 always is: it ships with the client, in
`lib/maestro-engine-2`. Maestro 3 is used if it is installed in `~/.maestro/engines/maestro-engine-3`
(under `$XDG_STATE_HOME/maestro` instead, if that variable is set).

**The flows decide which engine runs them.** The client finds the workspace's `config.yaml` and reads its
`version`:

- `version: 3` means Maestro 3.
- Anything else, or no `version`, or no config at all, means Maestro 2.

To find the config, the client looks in the flow's own folder and then in each folder above it. It stops at
the top of the git repository. A config passed with `--config` is used instead.

This is how the engine is chosen for `test`, `record`, `cloud`, `check-syntax`, and for the MCP tools
`run` (with `files` or `dir`) and `run_on_cloud`. One run uses one engine. The client refuses to run
flows written for different versions together, or flows for an engine that isn't installed.

Some requests have no flow files to go by. For those, the name says which engine is used:

| What                          | Maestro 2                     | Maestro 3                       |
|-------------------------------|-------------------------------|---------------------------------|
| Print what is on the screen   | `maestro hierarchy`           | `maestro hierarchy3`            |
| MCP: read the screen          | `inspect_screen`              | `inspect_screen3`               |
| MCP: learn the flow syntax    | `cheat_sheet`                 | `cheat_sheet3` (calls `syntax`) |
| MCP: `run` with inline `yaml` | the default                   | pass `version: 3`               |

The Maestro 3 column only appears when Maestro 3 is installed.

Everything else that involves devices but not flows uses Maestro 2: `list-devices`, `start-device`,
`query`, and the MCP tools `list_devices` and `take_screenshot`. Device IDs are the same in both engines,
so a device found by one can be used with the other.

## Commands and options only some engines support

The `maestro` command line is the same no matter which engine is behind it, so it includes some things
that not every engine supports:

- **Commands that need an optional method**, such as `maestro query` and `maestro start-device`.
- **Options that only one engine understands**, which the client forwards in a method's `options`.

In the client's code, each of these is annotated with `@EngineOnly`, listing the engines that support it.
Anything without the annotation either works with every engine or is handled by the client itself.

If a user runs a command or passes an option that the engine chosen for the run doesn't support, the
client rejects it with an error before starting the engine. `EngineSupportTest` lists everything that is annotated.

## Testing an engine against this document

`EngineConformanceTest`, in `maestro-cli`'s tests, calls each of these methods on an engine the same way
the client does, and checks the responses against this document. It runs with the other tests, against the
engine this build ships:

    ./gradlew :maestro-cli:test --tests '*EngineConformanceTest'

Checks that need a device are skipped unless you name one. You can also point the test at a different
engine:

| Variable                     | What it is                                                                   |
|------------------------------|------------------------------------------------------------------------------|
| `MAESTRO_CONFORMANCE_DEVICE` | A running device, used to check `screenshot`, `hierarchy` and `run`. The test flows don't open any app |
| `MAESTRO_CONFORMANCE_ENGINE` | The folder another engine is installed in (the one containing `engine.properties`) |
| `MAESTRO_CONFORMANCE_FLOWS`  | Test flows for an engine that uses a different flow syntax. See `src/test/resources/conformance` |
