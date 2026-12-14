package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.*
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import kotlinx.serialization.json.*
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApis

object InspectScreenTool {

    /** The screen as Maestro 2 reads it. */
    internal fun create(engine: EngineApi): RegisteredTool = create("inspect_screen", MAESTRO_2_DESCRIPTION) { engine }

    /**
     * The screen as Maestro 3 reads it. A screen belongs to no workspace, so nothing but the tool that is
     * called says which engine is to read it. What the text holds is the engine's own.
     */
    internal fun createForMaestro3(engines: EngineApis): RegisteredTool =
        create("inspect_screen3", MAESTRO_3_DESCRIPTION) { engines.maestro3("`inspect_screen3` reads the screen with Maestro 3") }

    private const val MAESTRO_3_DESCRIPTION =
        "Get the current screen as Maestro 3 reads it: every element a Maestro 3 selector can name, as JSON. " +
            "Use it in place of `inspect_screen` when writing or debugging Maestro 3 flows (flows of a workspace whose " +
            "`config.yaml` says `version: 3`): `inspect_screen` answers in Maestro 2's terms, which are not Maestro 3 selectors. " +
            "`cheat_sheet3` says how selectors name the elements listed here; where it says `inspect_screen`, it means this tool. " +
            "Always copy values verbatim from this output; never author them from a screenshot."

    private const val MAESTRO_2_DESCRIPTION = "Get the current screen's view hierarchy as compact JSON. " +
            "The payload has two top-level keys: `ui_schema` (one-time abbreviations + per-attribute defaults for this platform) " +
            "and `elements` (the tree, nested via `c` children). Keys on each element are abbreviated (e.g. `b`=bounds, `txt`=text, " +
            "`rid`=resource-id, `a11y`=accessibilityText/content-desc, `hint`=hintText, `cls`=class, `val`=value, `scroll`=scrollable, " +
            "`c`=children). Boolean flags (`clickable`, `checked`, `focused`, `selected`, `enabled`) only appear when non-default per `ui_schema.defaults`. " +
            "Zero-size and empty-container nodes are filtered out. " +
            "The abbreviated keys above are NOT valid Maestro selector keys. `tapOn` / `assertVisible` / etc. accept " +
            "`text`, `id`, `index`, and position matchers (`below`, `above`, `leftOf`, `rightOf`). " +
            "Map `a11y` to `text:` when authoring selectors; never pass `a11y` / `accessibilityText` as a selector. " +
            "Always copy `txt` values verbatim from this output; never author them from a screenshot, " +
            "which is a common source of hallucinated strings (e.g. an element showing a heart icon " +
            "looks like a \"Favorite\" button in a screenshot but has no such text in the hierarchy). " +
            "Maestro's `text:` matcher is full-string regex with IGNORE_CASE, so a partial string does " +
            "NOT match: `text: \"RNR 352\"` will miss an element whose real text is " +
            "`\"RNR 352 - Expo Launch with Cedric van Putten\"`. Use the full on-screen string, or " +
            "anchor with a regex like `\"RNR 352.*\"`."

    private fun create(name: String, description: String, engine: () -> EngineApi): RegisteredTool {
        return RegisteredTool(
            Tool(
                name = name,
                description = description,
                inputSchema = ToolSchema(
                    properties = buildJsonObject {
                        putJsonObject("device_id") {
                            put("type", "string")
                            put("description", "The ID of the device to get hierarchy from")
                        }
                    },
                    required = listOf("device_id")
                )
            )
        ) { request ->
            try {
                val deviceId = request.arguments?.get("device_id")?.jsonPrimitive?.content

                if (deviceId == null) {
                    return@RegisteredTool CallToolResult(
                        content = listOf(TextContent("device_id is required")),
                        isError = true
                    )
                }

                // The hierarchy comes as the engine words it for an agent, and is passed on as it is.
                val result = engine().call("hierarchy", buildJsonObject { put("device", deviceId) })

                CallToolResult(content = listOf(TextContent(result.getValue("hierarchy").jsonPrimitive.content)))
            } catch (e: Exception) {
                errorResult("Failed to inspect screen: ${e.message}")
            }
        }
    }

}
