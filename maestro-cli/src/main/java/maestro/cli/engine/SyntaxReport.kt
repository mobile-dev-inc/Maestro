package maestro.cli.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Path

/**
 * What an engine found wrong with the syntax of flow files: its `check_syntax`.
 *
 * The report is the engine's own, in a form of its choosing, and is printed as it is. All the client reads is
 * how the check went.
 */
internal class SyntaxReport(val output: String, val status: Status) {

    enum class Status {
        CLEAN,

        /** A flow has problems. */
        PROBLEMS,

        /** A file could not be read, whatever else was found. */
        UNREADABLE,
    }

    companion object {
        /**
         * Has [engine] check [files], named as the user named them, from [cwd]. A single `-` among them stands
         * for [stdin], a flow that is in no file. [options] are the engine's own, such as the form of the report.
         *
         * Throws [EngineApiException] when the engine cannot make the check at all.
         */
        fun ask(engine: EngineApi, files: List<String>, cwd: Path, stdin: String?, options: JsonObject): SyntaxReport {
            val answer = engine.call("check_syntax", buildJsonObject {
                putJsonArray("files") { files.forEach { add(it) } }
                put("cwd", cwd.toString())
                stdin?.let { put("stdin", it) }
                put("options", options)
            })
            val status = (answer["status"] as? JsonPrimitive)?.contentOrNull
            return SyntaxReport(
                output = (answer["output"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                status = Status.entries.firstOrNull { it.name.equals(status, ignoreCase = true) }
                    ?: throw EngineApiException("The Maestro engine did not say how the syntax check went: $status"),
            )
        }
    }
}
