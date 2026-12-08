import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import util.ApplePlatform
import util.IOSDeviceType
import xcuitest.installer.Context
import xcuitest.installer.IOSBuildProductsExtractor
import java.io.FileOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class ApplePlatformBuildProductsTest {

    @Test
    fun `finds the tvOS runner and host app in a build for a physical Apple TV`(@TempDir dir: Path) {
        val products = dir.resolve("Products").createDirectories()
        val target = dir.resolve("target").createDirectories()
        products.resolve("maestro-driver-tvos_maestro-driver-tvos_appletvos27.0-arm64.xctestrun").writeText("xctestrun")
        products.resolve("Debug-appletvos/maestro-driver-tvos.app").createDirectories()
            .resolve("Info.plist").writeText("plist")
        products.resolve("Debug-appletvos/maestro-driver-tvosUITests-Runner.app").createDirectories()
            .resolve("Info.plist").writeText("plist")

        val buildProducts = IOSBuildProductsExtractor(
            target = target,
            context = Context.CLI,
            deviceType = IOSDeviceType.REAL,
            platform = ApplePlatform.TVOS,
        ).extract(products.toString())

        assertThat(buildProducts.uiRunnerPath.name).isEqualTo("maestro-driver-tvosUITests-Runner.app")
        assertThat(buildProducts.hostAppPath?.name).isEqualTo("maestro-driver-tvos.app")
    }

    @Test
    fun `extracts zipped tvOS simulator runner and host apps`(@TempDir dir: Path) {
        val products = dir.resolve("driver-AppleTVSimulator").createDirectories()
        val debugDir = products.resolve("Debug-appletvsimulator").createDirectories()
        products.resolve("maestro-driver-tvos-config.xctestrun").writeText("xctestrun")
        createSingleEntryZip(debugDir.resolve("maestro-driver-tvos.zip"), "maestro-driver-tvos.app/Info.plist", "plist")
        createSingleEntryZip(
            debugDir.resolve("maestro-driver-tvosUITests-Runner.zip"),
            "maestro-driver-tvosUITests-Runner.app/Info.plist",
            "plist",
        )

        val buildProducts = IOSBuildProductsExtractor(
            target = dir.resolve("extracted").createDirectories(),
            context = Context.CLI,
            deviceType = IOSDeviceType.REAL,
            platform = ApplePlatform.TVOS,
        ).extract(products.toString())

        assertThat(buildProducts.uiRunnerPath.isDirectory).isTrue()
        assertThat(buildProducts.uiRunnerPath.name).isEqualTo("maestro-driver-tvosUITests-Runner.app")
        assertThat(buildProducts.hostAppPath?.isDirectory).isTrue()
        assertThat(buildProducts.hostAppPath?.name).isEqualTo("maestro-driver-tvos.app")
    }

    @Test
    fun `finds the runner in each bundled simulator driver available on classpath`(@TempDir dir: Path) {
        val classLoader = IOSBuildProductsExtractor::class.java.classLoader
        assertThat(classLoader.getResource(ApplePlatform.IOS.simulatorDriverDirectory)).isNotNull()

        for (platform in ApplePlatform.entries) {
            if (classLoader.getResource(platform.simulatorDriverDirectory) == null) continue
            val buildProducts = IOSBuildProductsExtractor(
                target = dir.resolve(platform.name).createDirectories(),
                context = Context.CLI,
                deviceType = IOSDeviceType.SIMULATOR,
                platform = platform,
            ).extract(platform.simulatorDriverDirectory)

            assertThat(buildProducts.uiRunnerPath.isDirectory).isTrue()
        }
    }

    private fun createSingleEntryZip(zipPath: Path, entryName: String, content: String) {
        ZipOutputStream(FileOutputStream(zipPath.toFile())).use { zos ->
            zos.putNextEntry(ZipEntry(entryName))
            zos.write(content.toByteArray())
            zos.closeEntry()
        }
    }
}
