package maestro.auth

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

class ApiKey {
    companion object {
        private val logger = LoggerFactory.getLogger(ApiKey::class.java)

        private val cachedAuthTokenFile: Path
            get() = Paths.get(System.getProperty("user.home"), ".mobiledev", "authtoken")

        private fun maestroCloudApiKey(): String? {
            return System.getenv("MAESTRO_CLOUD_API_KEY")
        }

        private fun getCachedAuthToken(): String? {
            if (!cachedAuthTokenFile.exists()) return null
            if (cachedAuthTokenFile.isDirectory()) return null
            restrictToOwner(cachedAuthTokenFile.parent, "rwx------")
            restrictToOwner(cachedAuthTokenFile, "rw-------")
            val cachedAuthToken = cachedAuthTokenFile.readText()
            return cachedAuthToken
        }

        fun getToken(): String? {
            return maestroCloudApiKey() ?: // Resolve API key from shell if set
            getCachedAuthToken() // Otherwise, if the user has already logged in, use the cached auth token
        }

        fun setToken(token: String?) {
            cachedAuthTokenFile.deleteIfExists()
            if (token == null) return

            // Restrict the directory first, so the new file is never reachable by other users
            cachedAuthTokenFile.parent.createDirectories()
            restrictToOwner(cachedAuthTokenFile.parent, "rwx------")
            cachedAuthTokenFile.createFile()
            restrictToOwner(cachedAuthTokenFile, "rw-------")
            cachedAuthTokenFile.writeText(token)
        }

        private fun restrictToOwner(path: Path, permissions: String) {
            try {
                path.setPosixFilePermissions(PosixFilePermissions.fromString(permissions))
            } catch (e: UnsupportedOperationException) {
                // Windows has no POSIX permissions
            } catch (e: IOException) {
                logger.warn("Could not restrict access to $path", e)
            }
        }
    }
}
