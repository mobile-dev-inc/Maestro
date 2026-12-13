# The engine API

The `maestro` client defines the command line and talks to people, to Maestro Cloud and to analytics. An
engine knows flows and devices: it reads flows, finds devices and runs the one on the other. This is what the
client asks of an engine, and so what an engine has to answer to be put behind the client.

An engine knows nothing of the cloud, of analytics, of reports or of the terminal, and has no command line
of its own: the API is the only way into it. It says what it supports nowhere: the client holds that, command
by command and option by option. See "What only some engines have".

## How the two talk

An engine is one program, which serves this API and nothing else. The client starts it as a process, and
talks to it over its stdin and stdout, one JSON object a line:

    -> {"id": 1, "method": "screenshot", "params": {"device": "emulator-5554"}}
    <- {"id": 1, "result": {"image": "..."}}

    -> {"id": 2, "method": "screenshot", "params": {"device": "nope"}}
    <- {"id": 2, "error": {"message": "Failed to take screenshot: Device with id nope is not connected"}}

    -> {"id": 3, "method": "run", "params": {"device": "emulator-5554", "flow": "/flows/login.yaml", "env": {}}}
    <- {"event": "command", "request": 3, "data": {"id": "2", "status": "running"}}
    <- {"id": 3, "result": {"status": "passed", "duration_ms": 4210}}

- Requests are answered as they finish, in any order. An answer carries the `id` of its request.
- While it carries out a request, an engine may say what it is doing, as events. An event names its
  `request` and comes before that request's answer. An event that is about no request names none.
- An error is a message, written for the person or agent who asked, and is shown to them as it is.
- Paths are absolute. Where a file is named as the user named it, the request says which folder that is from.
- stdout carries the API and nothing else. What an engine prints for a person to read goes to stderr, which
  the client leaves on the terminal.
- A device is connected to by the first request that names it and stays connected until the process ends.
- The client ends the process by closing its stdin. The engine then closes its devices and exits.
- No request can be taken back. A client that no longer wants a run ends the process, and starts another for
  what it asks next.

The client may start the engine with `--logs <folder>`, a folder for the engine to keep its log in, and with
`--verbose`, which has it print that log to stderr as well. It may start more than one engine, such as one
for each device it runs flows on at the same time.

## Methods

| Method         | What it is for                                                        |
|----------------|-----------------------------------------------------------------------|
| `devices`      | The devices there are                                                 |
| `screenshot`   | The screen of a device, as a picture                                  |
| `hierarchy`    | The screen of a device, as text                                       |
| `plan`         | Which flows a selection holds and in what order they run              |
| `check_syntax` | What is wrong with the syntax of flow files                           |
| `run`          | Runs one flow on one device                                           |

Some of what a method takes and answers is the engine's own. `options` is such a place: the client passes on
what the user asked for without reading it. So is text that is printed or handed on as it is, such as the
report of `check_syntax`. That leaves an engine free to check and to describe a screen in its own way.

Every method that works on devices takes `options`: how an engine finds a device and connects to it is its
own. A device is connected to with the `options` of the request that names it first.

### `devices`

Takes `options`. Answers `devices`, in the order the engine finds them, each with:

| Field       | What it is                                                                          |
|-------------|-------------------------------------------------------------------------------------|
| `device_id` | What other methods take as `device`                                                 |
| `name`      | What a person would call it                                                         |
| `platform`  | `android`, `ios` or `web`                                                           |
| `type`      | `real`, `simulator`, `emulator` or `browser`                                       |
| `connected` | Whether it is up. One that is not would have to be started first                    |
| `model`     | Which kind of device it is, named as Maestro Cloud names it. Empty when not known   |
| `os`        | The system on it, named the same way. Empty when not known                          |

### `screenshot`

Takes `device` and `options`. Answers `image`, the screen as a PNG or a JPEG, in base64. Which of the two is
the engine's to choose, and may differ from one device to the next.

### `hierarchy`

Takes `device` and `options`. Answers `hierarchy`, the screen's view hierarchy as text. The client does not
read it: `maestro hierarchy` prints it, and the MCP server hands it to an agent. The form of the text is the
engine's own. Where an engine has more than one form, its `options` say which: what the user asked of
`maestro hierarchy` is among them, and the MCP server asks with none.

### `plan`

Says which flows a selection holds and in what order they run, without running them.

| Param                          | What it is                                                                   |
|--------------------------------|------------------------------------------------------------------------------|
| `flows`                        | Flow files or folders of them                                                |
| `config`                       | A workspace configuration to use in place of the one the flows come with     |
| `include_tags`, `exclude_tags` | Which flows of a folder to take                                              |
| `env`                          | What the flows are given                                                     |
| `workspace`                    | `true` to be told what it takes to run the flows somewhere else              |
| `app_id`                       | An app to check the flows against                                            |

Answers `groups`, in the order they run. A group has `ordered`, whether its flows have to run one after
another in the order given, where the flows of other groups may be spread over devices, `stop_on_failure`,
whether the flows after one that fails are left out, and `flows`, each with:

| Field        | What it is                                                                         |
|--------------|------------------------------------------------------------------------------------|
| `path`       | The flow file                                                                      |
| `name`       | What the flow goes by: the name it declares, or else its file's                    |
| `tags`       | The tags it declares, when it declares some                                        |
| `properties` | The properties it declares for reports, by name, when it declares some             |
| `url`        | Where it starts, when it runs in a browser and not on an app                       |

What the workspace's configuration asks of a run comes with them, when it asks for something: `output_dir`,
where it wants the files of its runs, as it is written there, and `options`, the engine's own, which the
client hands back with each `run` of these flows.

With `workspace`, it also answers `workspace`: `root`, the folder the flows are in, `files`, every file the
flows need, `config`, a workspace configuration that selects the same flows wherever the files are taken, and
`env`, what the flows are given once the engine has added what it adds. With `app_id`, flows that are not for
that app are an error. Both take `flows` that name one file or one folder.

### `check_syntax`

| Param     | What it is                                                                            |
|-----------|---------------------------------------------------------------------------------------|
| `files`   | The flow files, as the user named them, which is how the report names them            |
| `cwd`     | The folder those names are from                                                       |
| `stdin`   | The text of a flow that is in no file, for which `files` holds a single `-`           |
| `options` | The engine's own, such as the form of the report                                      |

Answers `output`, the report as it is to be printed, and `status`: `clean`, `problems` when a flow has
some, or `unreadable` when a file could not be read. The client prints the one and exits by the other.

### `run`

Runs one flow on one device. Which flows to run, in what order and on which devices is the client's to
decide: it asks for one run after another, and tells people what came of them.

| Param       | What it is                                                                               |
|-------------|------------------------------------------------------------------------------------------|
| `device`    | The device to run on                                                                     |
| `flow`      | The flow, as a file                                                                      |
| `yaml`      | The text of a flow that is in no file. A request has one of `flow` and `yaml`            |
| `env`       | What the flow is given, by name. The engine adds only what it knows of the run itself    |
| `artifacts` | A folder for the files the run leaves. Without it, the run leaves none                   |
| `recording` | A file to record the screen of the device to while the flow runs                         |
| `options`   | The engine's own: what the user asked of it, and what its `plan` asked to be handed back |

Answers `status`, `passed` or `failed`, and `duration_ms`. A flow that failed has an `error`:

| Field     | What it is                                                                               |
|-----------|------------------------------------------------------------------------------------------|
| `message` | What went wrong, in a line or a few                                                      |
| `command` | The `id` of the command the flow failed at, when it failed at one                        |
| `hint`    | What may help, when the engine has something to say beside the message                   |
| `detail`  | What went wrong as it reads best at a terminal, when that is not the message             |

A flow that cannot be read has failed, as one whose command failed has. The request itself is an error only
when no flow could be run at all, such as when the device cannot be connected to.

With `recording`, the screen of the device is recorded to that file, an MP4 of H.264 video, from before the flow
starts until it has ended. The file is whole by the time the run is answered, and the answer has a `recording` too:
`started_at`, when the recording began, in milliseconds since 1970, and `duration_ms`, how long it went on.
A flow that failed was recorded all the same. A recording that cannot be made is an error of the request.

While the flow runs, three events say what it is doing.

`flow` comes once, before anything runs. It has the `name` of the flow and its `commands`, as a tree:

| Field                     | What it is                                                                  |
|---------------------------|-----------------------------------------------------------------------------|
| `id`                      | What `command` events call it                                               |
| `text`                    | What describes it to a person                                               |
| `yaml`                    | How it was written, when it was written in a file                           |
| `hidden`                  | `true` when it is not for showing, such as the configuration a flow starts with |
| `commands`                | The commands it runs, when it runs others: an empty list when it has none   |
| `on_start`, `on_complete` | What the flow it runs has before and after its commands                     |

The flow itself has `on_start` and `on_complete` beside its `commands` in the same way.

`command` comes each time something about a command changes, with its `id` and only what is new:

| Field         | What it is                                                                          |
|---------------|-------------------------------------------------------------------------------------|
| `status`      | `pending`, `running`, `completed`, `failed`, `warned` or `skipped`. A command that runs again is `pending` once more |
| `error`       | What failed it                                                                      |
| `duration_ms` | How long it ran, once it has ended                                                  |
| `text`        | What describes it once its scripts are evaluated                                    |
| `runs`        | How many times it has run                                                           |
| `logs`        | What it logged                                                                      |
| `insight`     | Something worth telling about it, as a `level` and a `message`                      |

An `insight` has the level `info` or `warning`. One that no longer holds comes once more, with the level
`none`.

An engine may run commands besides those of the flow, such as one that sets the flow's variables. `flow`
does not list them. The first `command` event about one says its `text`, and `hidden` when it is not for
showing. A client that only draws the commands of the flow passes over an `id` it was not told of.

`action` comes as something is done to the screen, and again as it ends, for a viewer to draw. It has a
`type` and a `status`, `started`, `completed` or `failed`. A `tap` has its `point`, a `swipe` its `start`,
`end` and `duration_ms`, and `input_text` its `text_length`. Points are fractions of the screen, `x` and `y`
from 0 to 1.

## Events about no request

`connected` says that the engine has connected to a device: its `device_id`, `platform` and `type`, as
`devices` gives them.

## What not every engine has

No engine has to have these. The client knows which engines do, and asks no other: see "What only some
engines have".

### `start_device`

Starts a device, and answers once it is up.

| Param     | What it is                                                                               |
|-----------|------------------------------------------------------------------------------------------|
| `device`  | A device that `devices` lists as not connected                                           |
| `options` | The engine's own. Without `device`, they say which kind of device to start, and one is made first when there is none like it |

Answers `device_id`, which is what other methods take as `device`.

A device may take something that is not installed, which takes a person to agree to and a terminal to install
at. The engine then starts nothing and answers `missing`: the `system_image` it takes, and `install`, the
command that installs it, as a list of its arguments. The client asks the person, runs the command at the
terminal, and asks again.

What the engine says of its progress meanwhile is for a person to read, and goes to stderr.

### `query`

The elements on a device's screen that match what is asked for.

| Param     | What it is                                                     |
|-----------|----------------------------------------------------------------|
| `device`  | The device, as `devices` calls it                              |
| `text`    | A regular expression for what an element reads                 |
| `id`      | A regular expression for what an element is called             |
| `options` | The engine's own, among them how the device is connected to    |

One of `text` and `id` is required, and an element has to match both when both are there.

Answers `elements`, a list. What an element is made of is the engine's own: the client prints each as JSON.

## What only some engines have

The command line is one, whichever engine is behind it, and holds more than every engine has: the commands
that take a method not every engine has, and options that mean something to one engine only, which the client
passes on among the `options` of a method without reading them. Each of these is marked with the engines that
have it (`EngineOnly`). What is not marked is asked of every engine, or is the client's own to do.

The client turns down a command or an option that the engine in use does not have, before it starts the
engine. `EngineSupportTest` lists what is marked.

## Holding an engine to this

`EngineConformanceTest`, among the tests of `maestro-cli`, asks an engine for each of these methods the way
the client does, and checks what it answers against this file. It runs with the other tests, against the
engine this build ships:

    ./gradlew :maestro-cli:test --tests '*EngineConformanceTest'

What takes a device is skipped unless one is named, and another engine can be put in its place:

| Variable                     | What it is                                                                   |
|------------------------------|------------------------------------------------------------------------------|
| `MAESTRO_CONFORMANCE_DEVICE` | A device that is up, to check `screenshot`, `hierarchy` and `run` on. The flows it runs open no app |
| `MAESTRO_CONFORMANCE_ENGINE` | The folder another engine is installed in, the one with its `engine.properties` |
| `MAESTRO_CONFORMANCE_FLOWS`  | Flows for an engine that reads them written another way: see `src/test/resources/conformance` |
