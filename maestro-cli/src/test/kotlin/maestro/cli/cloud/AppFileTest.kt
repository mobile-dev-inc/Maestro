package maestro.cli.cloud

import com.google.common.truth.Truth.assertThat
import maestro.cli.CliError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** What the client reads out of an app before it sends it to Maestro Cloud. */
class AppFileTest {

    @TempDir
    lateinit var dir: Path

    @Test
    fun `an iOS app built for a simulator says which app it is`() {
        val app = AppFile.read(writeIosApp(dir.resolve("app.zip"), bundleId = "com.example.ios").toFile())!!

        assertThat(app.id).isEqualTo("com.example.ios")
        assertThat(app.platform).isEqualTo(Platform.IOS)
    }

    @Test
    fun `an iOS app built for a device is refused, as the cloud runs simulators`() {
        val forDevice = writeIosApp(dir.resolve("app.zip"), builtFor = "iphoneos").toFile()

        assertThat(assertThrows<CliError> { AppFile.read(forDevice) }.message)
            .isEqualTo("App build target 'iphoneos' not supported, set build target to 'iphonesimulator'")
    }

    @Test
    fun `the app nearest the top of the archive is the one that is read, and a watch app is passed over`() {
        val archive = dir.resolve("app.zip")
        fun info(bundleId: String) = """
            <?xml version="1.0" encoding="UTF-8"?>
            <plist version="1.0"><dict>
                <key>CFBundleName</key><string>Example</string>
                <key>CFBundleIdentifier</key><string>$bundleId</string>
                <key>DTPlatformName</key><string>iphonesimulator</string>
                <key>MinimumOSVersion</key><string>15.0</string>
            </dict></plist>
        """.trimIndent().toByteArray()
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            mapOf(
                "Payload/Example.app/Watch/Wrist.app/Info.plist" to "com.example.watch",
                "Payload/Example.app/PlugIns/Share.app/Info.plist" to "com.example.share",
                "Payload/Example.app/Info.plist" to "com.example.ios",
            ).forEach { (name, bundleId) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(info(bundleId))
                zip.closeEntry()
            }
        }

        assertThat(AppFile.read(archive.toFile())!!.id).isEqualTo("com.example.ios")
    }

    @Test
    fun `an app that does not say which app it is is refused`() {
        val archive = dir.resolve("app.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry("Example.app/Info.plist"))
            zip.write("""<plist version="1.0"><dict><key>CFBundleName</key><string>Example</string></dict></plist>""".toByteArray())
            zip.closeEntry()
        }

        assertThat(assertThrows<CliError> { AppFile.read(archive.toFile()) }.message).isEqualTo("Unable to find bundleId")
    }

    @Test
    fun `where a browser's flows start stands in for an app`() {
        val manifest = Files.writeString(dir.resolve("manifest.json"), """{"url": "https://example.com"}""").toFile()

        val app = AppFile.read(manifest)!!

        assertThat(app.id).isEqualTo("https://example.com")
        assertThat(app.platform).isEqualTo(Platform.WEB)
    }

    @Test
    fun `a file that is no app is told apart from one`() {
        assertThat(AppFile.read(Files.writeString(dir.resolve("notes.zip"), "not an app").toFile())).isNull()
        assertThat(AppFile.read(Files.writeString(dir.resolve("other.json"), """{"url": "x", "more": 1}""").toFile())).isNull()
    }

    @Test
    fun `a file is sent as it is, and an app's folder as an archive of it`() {
        val file = writeIosApp(dir.resolve("app.zip")).toFile()
        val folder = Files.createDirectories(dir.resolve("Example.app"))
        Files.writeString(folder.resolve("Info.plist"), "plist")
        val out = Files.createDirectories(dir.resolve("out"))

        assertThat(AppFile.archived(file, out)).isEqualTo(file)
        val archive = AppFile.archived(folder.toFile(), out)
        assertThat(archive.toPath()).isEqualTo(out.resolve("Example.app.zip"))
        assertThat(ZipFile(archive).use { zip -> zip.entries().asSequence().map { it.name }.toList() })
            .contains("Example.app/Info.plist")
    }
}
