package maestro.cli.cloud

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes an archive of an iOS app to [archive], as far as the client reads one: the `Info.plist` that says
 * which app it is and what it was built for.
 */
internal fun writeIosApp(archive: Path, bundleId: String = "com.example.app", builtFor: String = "iphonesimulator"): Path {
    val info = """
        <?xml version="1.0" encoding="UTF-8"?>
        <plist version="1.0">
        <dict>
            <key>CFBundleName</key><string>Example</string>
            <key>CFBundleIdentifier</key><string>$bundleId</string>
            <key>DTPlatformName</key><string>$builtFor</string>
            <key>MinimumOSVersion</key><string>15.0</string>
        </dict>
        </plist>
    """.trimIndent()
    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
        zip.putNextEntry(ZipEntry("Example.app/Info.plist"))
        zip.write(info.toByteArray())
        zip.closeEntry()
    }
    return archive
}
