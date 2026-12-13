package maestro.cli.cloud

import com.dd.plist.NSDictionary
import com.dd.plist.PropertyListParser
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.hominux.compress4j.archivers.zip.ZipArchiveCreator
import maestro.cli.CliError
import net.dongliu.apk.parser.ApkFile
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * What the client reads out of an app that is to be sent to Maestro Cloud: which app it is, [id], and what it
 * runs on. The cloud runs iOS apps built for a simulator and Android apps built for arm64, and an app that is
 * neither is refused here, before it is sent.
 */
internal class AppFile(val id: String, val platform: Platform) {

    companion object {

        /** [app] as the cloud takes it: a file as it is, and an app's folder archived into [dir]. */
        fun archived(app: File, dir: Path): File = if (app.opens()) app else zipApp(app.absoluteFile, dir)

        /**
         * Which app [file] holds, or null when it holds none that is known. Throws [CliError] for an app that
         * the cloud cannot run, or that does not say what it is.
         */
        fun read(file: File): AppFile? = try {
            browserStart(file)?.let { AppFile(it, Platform.WEB) }
                ?: iosApp(file)
                ?: androidApp(file)
        } catch (e: CliError) {
            throw e
        } catch (e: Exception) {
            throw CliError(e.message ?: e.toString())
        }

        /** Where a browser's flows start, which stands in for an app: a file that says `{"url": ...}`. */
        private fun browserStart(file: File): String? = try {
            val manifest = JSON.readTree(file)
            manifest?.takeIf { it.isObject && it.size() == 1 }?.get("url")?.takeIf { it.isValueNode && !it.isNull }?.asText()
        } catch (_: IOException) {
            null
        }

        private val watchInfoPlist = Regex(".*/Watch/.+\\.app/Info\\.plist$", RegexOption.IGNORE_CASE)

        /** An archive of an iOS app: what the `Info.plist` nearest the top says, a watch app's aside. */
        private fun iosApp(file: File): AppFile? {
            try {
                ZipFile(file).use { zip ->
                    var info: ZipEntry? = null
                    var depth = Int.MAX_VALUE
                    for (entry in zip.entries()) {
                        if (watchInfoPlist.matches(entry.name) || !entry.name.lowercase().endsWith(".app/info.plist")) continue
                        val entryDepth = entry.name.split("/").size
                        if (entryDepth < depth) {
                            info = entry
                            depth = entryDepth
                        }
                    }
                    if (info == null) return null
                    val plist = zip.getInputStream(info).use { PropertyListParser.parse(it) as NSDictionary }
                    fun said(key: String) = plist.objectForKey(key)?.toString()
                    said("CFBundleName") ?: said("CFBundleDisplayName") ?: throw CliError("Unable to find app name")
                    val bundleId = said("CFBundleIdentifier") ?: throw CliError("Unable to find bundleId")
                    val builtFor = said("DTPlatformName") ?: throw CliError("Unable to find DTPlatformName")
                    said("MinimumOSVersion") ?: throw CliError("Unable to find MinimumOSVersion")
                    if (builtFor != "iphonesimulator") {
                        throw CliError("App build target '$builtFor' not supported, set build target to 'iphonesimulator'")
                    }
                    return AppFile(bundleId, Platform.IOS)
                }
            } catch (_: IOException) {
                return null
            }
        }

        private fun androidApp(file: File): AppFile? {
            try {
                ApkFile(file).use { apk ->
                    val packageName = apk.apkMeta.packageName
                    val architectures = try {
                        ZipFile(file).use { zip ->
                            zip.entries().asSequence()
                                .map { it.name }
                                .filter { it.startsWith("lib/") && it.count { c -> c == '/' } == 2 }
                                .map { it.substringAfter("lib/").substringBefore("/") }
                                .distinct().toList()
                        }
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (architectures.isNotEmpty() && "arm64-v8a" !in architectures) {
                        throw CliError("APK does not support arm64-v8a architecture. Found: $architectures")
                    }
                    return AppFile(packageName, Platform.ANDROID)
                }
            } catch (_: IOException) {
                return null
            }
        }

        /** Whether this is a file that can be read, which an app's folder is not. */
        private fun File.opens(): Boolean = try {
            inputStream().close()
            true
        } catch (_: Exception) {
            false
        }

        private val JSON = jacksonObjectMapper()
    }
}

/** Zips [appFile], a file or an app bundle directory, into [tmpDir] and returns the archive. */
internal fun zipApp(appFile: File, tmpDir: Path): File {
    val zip = tmpDir.resolve(appFile.name + ".zip")
    ZipArchiveCreator.builder(zip).build().use { creator ->
        if (appFile.isDirectory) {
            creator.addDirectoryRecursively(appFile.name, appFile.toPath())
        } else {
            creator.addFile(appFile.toPath())
        }
    }
    return zip.toFile()
}
