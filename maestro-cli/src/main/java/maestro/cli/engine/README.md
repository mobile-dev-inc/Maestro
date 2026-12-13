# The engine API

The `maestro` client defines the command line and talks to people, to Maestro Cloud and to analytics. An
engine knows flows and devices: it reads flows, finds devices and runs the one on the other. This is what the
client asks of an engine, and so what an engine has to answer to be put behind the client.

An engine knows nothing of the cloud, of analytics, of reports or of the terminal. It says what it supports
nowhere: the client holds that, command by command.

## How the two talk

The client starts the engine as a process, the class that `api-main-class` names in the engine's
`engine.properties`, and talks to it over its stdin and stdout, one JSON object a line:

    -> {"id": 1, "method": "screenshot", "params": {"device": "emulator-5554"}}
    <- {"id": 1, "result": {"png": "..."}}

    -> {"id": 2, "method": "screenshot", "params": {"device": "nope"}}
    <- {"id": 2, "error": {"message": "Failed to take screenshot: Device with id nope is not connected"}}

    <- {"event": "viewer", "data": {...}}

- Requests are answered as they finish, in any order. An answer carries the `id` of its request.
- An error is a message, written for the person or agent who asked, and is shown to them as it is.
- Paths are absolute. Where a file is named as the user named it, the request says which folder that is from.
- stdout carries the API and nothing else. What an engine prints for a person to read goes to stderr, which
  the client leaves on the terminal.
- A device is connected to by the first request that names it and stays connected until the process ends.
- The client ends the process by closing its stdin. The engine then closes its devices and exits.

## Methods

| Method         | What it is for                                                        |
|----------------|-----------------------------------------------------------------------|
| `devices`      | The devices there are                                                 |
| `screenshot`   | The screen of a device, as a picture                                  |
| `hierarchy`    | The screen of a device, as text                                       |
| `plan`         | Which flows a selection holds and in what order they run              |
| `check_syntax` | What is wrong with the syntax of flow files                           |
| `run`          | Runs flows on a device                                                |

Some of what a method takes and answers is the engine's own. `options` is such a place: the client passes on
what the user asked for without reading it. So is text that is printed or handed on as it is, such as the
report of `check_syntax`. That leaves an engine free to check and to describe a screen in its own way.

### `devices`

Takes nothing. Answers `devices`, in the order the engine finds them, each with:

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

Takes `device`. Answers `png`, the screen as a PNG in base64.

### `hierarchy`

Takes `device`. Answers `hierarchy`, the screen's view hierarchy as text for an agent to read. The form of
the text is the engine's own.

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

Answers `groups`, in the order they run. A group has `flows`, each with its `path` and, when it runs in a
browser, the `url` it starts at, and `stop_on_failure`: whether the flows after one that fails are left out.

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

Takes `device`, `env`, and the flows to run: `yaml`, the text of one, `files`, or `dir` with
`include_tags` and `exclude_tags`. Answers `success` and `output`, what happened flow by flow.

While it runs, `viewer` events say what it is doing: the commands of the flow and their state, and the taps,
swipes and text sent to the device.

## Commands an engine runs whole

Some commands are not asked for through the API. The client hands the invocation to the engine as it was
typed: it starts the class that `main-class` names, with the user's arguments and the terminal, and exits
with its exit code. `EngineCommand` marks them. The client still defines such a command, and prints its
help; the engine declares it a second time to read its arguments, and `CommandDefinitionsTest` holds the two
together.
