package maestro.cli.util

import java.nio.file.Path
import java.nio.file.Paths

object AndroidEnvUtils {

    private val androidUserHome: Path
        get() {
            if (System.getenv("ANDROID_USER_HOME") != null) {
                return Paths.get(System.getenv("ANDROID_USER_HOME"))
            }

            return Paths.get(System.getProperty("user.home"), ".android")
        }

    /**
     * Returns SDK versions that are used by AVDs present in the system.
     */
    val androidEmulatorSdkVersions: List<String>
        get() {
            val iniFiles = androidUserHome.resolve("avd").toFile()
                .listFiles { file -> file.extension == "ini" }
                ?.map { it } ?: emptyList()

            val versions = iniFiles
                .mapNotNull { iniFile -> iniFile.readLines().firstOrNull { it.startsWith("target=") } }
                .map { line -> line.split('=') }
                .filter { lineParts -> lineParts.size == 2 }
                .map { lineParts -> lineParts[1] }
                .distinct()
                .toList()

            return versions
        }
}
