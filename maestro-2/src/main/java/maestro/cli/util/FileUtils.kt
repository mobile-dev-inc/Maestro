package maestro.cli.util

import maestro.orchestra.workspace.isWorkspaceConfigFile
import maestro.orchestra.yaml.YamlCommandReader
import java.io.File

object FileUtils {

    fun File.isWebFlow(): Boolean {
        if (isDirectory) {
            return listFiles()
                ?.any { it.isWebFlow() }
                ?: false
        }

        val isYaml =
            name.endsWith(".yaml", ignoreCase = true) ||
            name.endsWith(".yml", ignoreCase = true)

        if (!isYaml || isWorkspaceConfigFile(toPath())) {
            return false
        }

        val config = YamlCommandReader.readConfig(toPath())
        return config.url != null
    }

}
