# Maestro MCP Server

## Overview

The Maestro MCP (Model Context Protocol) server enables LLM-driven automation and orchestration of Maestro commands and device management. It serves two primary functions for calling LLMs:
- enables LLMs to directly control and interact with devices using Maestro device capabilities
- enables LLMs to write, validate, and run Maestro code (flows)

The MCP server is designed to be extensible, maintainable, and easy to run as part of the Maestro CLI. It supports real-time device management, app automation, and more, all via a standardized protocol.

## Features

- Exposes Maestro device and automation commands as MCP tools
- Supports listing, launching, and interacting with devices
- Supports running inline flow YAML, specific test files, or entire flow directories (syntax is validated on execution)
- Easily extensible: add new tools with minimal boilerplate
- Includes a test script and config for automated validation

## Running the MCP Server

To use the MCP server as an end user, after following the maestro install instructions run:

```
maestro mcp
```

This launches the MCP server via the Maestro CLI, exposing Maestro tools over STDIO for LLM agents and other clients.

The command also starts Maestro Viewer as a local HTTP server in the same process and prints its URL to stderr:

```
mcp_viewer_ready http://127.0.0.1:<port>
```

Use `maestro mcp --no-viewer` to disable it, or `maestro mcp --viewer-port 9999` to choose a fixed port.

## Viewer development

The viewer is authored as a small React app in `maestro-cli/mcp-viewer` using npm, Vite, and Tailwind CSS v4.

For fast UI iteration without rebuilding the CLI or running the MCP server:

```
cd maestro-cli/mcp-viewer
npm install
npm run dev
```

For the CLI distribution, Gradle runs `npm run build`, which compiles the React app and inlines the generated JavaScript and CSS into one HTML resource at `maestro-cli/mcp-viewer/build/raw/index.html`.

What a run is doing reaches the viewer as events from the engine: the `flow`, `command` and `action` events of a `run`, and `connected` (see the engine API, below). `ViewerEvents` puts them the way the page reads them, and the server streams that to connected browsers with `GET /api/events/stream`. Keep the payloads small and generic until the MCP server and Maestro driver event boundaries are more settled.

## Developing

## Extending the MCP Server

To add a new tool:
1. Create a new file in `maestro-cli/src/main/java/maestro/cli/mcp/tools/` following the same patterns as the other tools. A tool that works on a device asks the engine for it through `EngineApi`; if the engine API has no method for what the tool needs, add one in `maestro-engine-2/src/main/java/maestro/cli/engineapi/`.
2. Add your tool to the `addTools` call in `McpServer.kt`
3. Build the CLI with `./gradlew :maestro-cli:installDist`
4. Test your tool by running `./maestro-cli/src/test/mcp/test-single-mcp-tool.sh` with appropriate args for your tool

## Evals testing

When testing a Maestro MCP tool, it's important to test not only that it works correctly but that LLMs can call it correctly and use the output appropriately. This happens less frequently than is expected. Make sure to add relevant test cases to our evals framework in `./maestro-cli/src/test/mcp/maestro-evals.yaml`, and then run the eval test suite with:

```
ANTHROPIC_API_KEY=<your_key> ./maestro-cli/src/test/mcp/run-mcp-server-evals.sh
```

## Implementation Notes & Rationale

### Using forked version of official kotlin MCP SDK

The [official MCP Kotlin SDK](https://github.com/modelcontextprotocol/kotlin-sdk) can't be used directly because it requires Java 21 and Kotlin 2.x, while Maestro is built on Java 8 and Kotlin 1.8.x for broad compatibility. However, we want to be able to benefit from features added to the SDK since the MCP spec is changing rapidly. So we created a fork that "downgrades" the reference SDK to Java 8 and Kotlin 1.8.22.


### Where the MCP server runs

The server, its tools and the viewer are part of `maestro-cli`, the `maestro` command itself, which links against no engine. What a tool does on a device (`list_devices`, `inspect_screen`, `take_screenshot`, `run`) it asks of an engine through the engine API: the engine runs as a second process for the length of the session, and the two exchange one JSON object a line over the engine's stdin and stdout. The methods and events are laid down in `maestro-cli/src/main/java/maestro/cli/engine/README.md`.

- **One server, any engine:** the server depends on the API, not on the code behind it, so it can serve whichever engine a call needs.
- **Small contract:** an engine offers a handful of methods, and says what a run is doing as it goes. It needs no MCP SDK and no knowledge of MCP or of the viewer.
- **One flow a run:** an engine runs one flow at a time. The `run` tool runs files one after another, and asks the engine which flows a folder holds and in what order (`plan`).
- **Cloud tools:** `list_cloud_devices`, `run_on_cloud`, `get_cloud_run_status` and `describe_cloud_run` talk to Maestro Cloud from here, as `maestro cloud` does. `run_on_cloud` asks the engine which flows it is given and which files they need (`plan`), and packages them itself.

### Potential Future Improvements

- **Streamable HTTP:** The MCP tool channel currently uses STDIO; the viewer-side HTTP server is unrelated. Adding a Streamable HTTP transport for MCP tool calls is still future work.
