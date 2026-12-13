package maestro.engine.report

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import maestro.ai.cloud.Defect
import maestro.engine.util.CiUtils
import maestro.engine.util.EnvUtils
import maestro.engine.util.IOSEnvUtils
import maestro.debuglog.DebugLogStore
import maestro.debuglog.LogConfig
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.config.Configurator
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.*
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists


// TODO(bartekpacia): Rename to TestOutputReporter, because it's not only for "debug" stuff
object TestDebugReporter {

    private val logger = LogManager.getLogger(TestDebugReporter::class.java)
    private val mapper = jacksonObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL)
        .setSerializationInclusion(JsonInclude.Include.NON_EMPTY).writerWithDefaultPrettyPrinter()
    private val folderNameFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss")

    private var debugOutputPath: Path? = null
    private var debugOutputPathAsString: String? = null
    private var flattenDebugOutput: Boolean = false
    private var sessionFolderName: String? = null

    // AI outputs must be saved separately at the end of the flow.
    fun saveSuggestions(outputs: List<FlowAIOutput>, path: Path) {
        val outputsWithContent = outputs.filter { it.screenOutputs.isNotEmpty() }
        if (outputsWithContent.isEmpty()) return

        // This mutates the output.
        outputsWithContent.forEach { output ->
            // Write AI screenshots. Paths need to be changed to the final ones.
            val updatedOutputs = output.screenOutputs.map { newOutput ->
                val screenshotFilename = newOutput.screenshotPath.name
                val screenshotFile = File(path.absolutePathString(), screenshotFilename)
                newOutput.screenshotPath.copyTo(screenshotFile)
                newOutput.copy(screenshotPath = screenshotFile)
            }

            output.screenOutputs.clear()
            output.screenOutputs.addAll(updatedOutputs)

            // Write AI JSON output
            val jsonFilename = "ai-(${output.flowName.replace("/", "_")}).json"
            val jsonFile = File(path.absolutePathString(), jsonFilename)
            mapper.writeValue(jsonFile, output)
        }

        HtmlAITestSuiteReporter().report(outputsWithContent, path.toFile())
    }

    private fun logSystemInfo() {
        logger.info("Debug output path: {}", getDebugOutputPath().absolutePathString())

        // Disable specific gRPC and Netty loggers
        Configurator.setLevel("io.grpc.netty.NettyClientHandler", Level.OFF)
        Configurator.setLevel("io.grpc.netty", Level.OFF)
        Configurator.setLevel("io.netty", Level.OFF)

        val logger = LogManager.getLogger("MAESTRO")
        logger.info("---- System Info ----")
        logger.info("Maestro Version: ${EnvUtils.CLI_VERSION ?: "Undefined"}")
        logger.info("CI: ${CiUtils.getCiProvider() ?: "Undefined"}")
        logger.info("OS Name: ${EnvUtils.OS_NAME}")
        logger.info("OS Version: ${EnvUtils.OS_VERSION}")
        logger.info("Architecture: ${EnvUtils.OS_ARCH}")
        logger.info("Java Version: ${EnvUtils.getJavaVersion()}")
        logger.info("Xcode Version: ${IOSEnvUtils.xcodeVersion}")
        logger.info("Flutter Version: ${EnvUtils.getFlutterVersionAndChannel().first ?: "Undefined"}")
        logger.info("Flutter Channel: ${EnvUtils.getFlutterVersionAndChannel().second ?: "Undefined"}")
        logger.info("---------------------")
    }

    /**
     * Calls to this method should be done as soon as possible, to make all
     * loggers use our custom configuration rather than the defaults.
     */
    fun install(debugOutputPathAsString: String? = null, flattenDebugOutput: Boolean = false, printToConsole: Boolean) {
        this.debugOutputPathAsString = debugOutputPathAsString
        this.flattenDebugOutput = flattenDebugOutput
        this.sessionFolderName = folderNameFormatter.format(LocalDateTime.now())
        // The path is worked out again from what was just set, not kept from an install before this one.
        debugOutputPath = null
        val path = getDebugOutputPath()
        LogConfig.configure(logFileName = path.absolutePathString() + "/maestro.log", printToConsole = printToConsole)
        logSystemInfo()
        DebugLogStore.logSystemInfo()
    }

    fun getDebugOutputPath(): Path {
        if (debugOutputPath != null) return debugOutputPath as Path

        val debugOutput = when {
            flattenDebugOutput -> Paths.get(debugOutputPathAsString ?: System.getProperty("user.home"))
            else -> buildDefaultDebugOutputPath(debugOutputPathAsString)
        }

        if (!debugOutput.exists()) {
            Files.createDirectories(debugOutput)
        }
        debugOutputPath = debugOutput
        return debugOutput
    }

    private fun buildDefaultDebugOutputPath(customRootPath: String? = null): Path {
        val foldername = sessionFolderName
            ?: folderNameFormatter.format(LocalDateTime.now())
        return when {
            customRootPath != null -> Paths.get(customRootPath, ".maestro", "tests", foldername)
            else -> EnvUtils.xdgStateHome().resolve("tests").resolve(foldername)
        }
    }
}

data class FlowAIOutput(
    @JsonProperty("flow_name") val flowName: String,
    @JsonProperty("flow_file_path") val flowFile: File,
    @JsonProperty("outputs") val screenOutputs: MutableList<SingleScreenFlowAIOutput> = mutableListOf(),
)

data class SingleScreenFlowAIOutput(
    @JsonProperty("screenshot_path") val screenshotPath: File,
    val defects: List<Defect>,
)
