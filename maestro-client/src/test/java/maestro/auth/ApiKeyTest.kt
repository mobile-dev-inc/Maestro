package maestro.auth

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.inputStream
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

@DisabledOnOs(OS.WINDOWS)
class ApiKeyTest {

    @TempDir
    lateinit var home: Path

    private val originalHome = System.getProperty("user.home")
    private val directory get() = home.resolve(".mobiledev")
    private val tokenFile get() = directory.resolve("authtoken")

    @BeforeEach
    fun setUp() {
        assumeTrue(System.getenv("MAESTRO_CLOUD_API_KEY") == null)
        System.setProperty("user.home", home.toString())
    }

    @AfterEach
    fun tearDown() {
        System.setProperty("user.home", originalHome)
    }

    @Test
    fun `a saved token is readable only by its owner until it is cleared`() {
        ApiKey.setToken("token")

        assertThat(ApiKey.getToken()).isEqualTo("token")
        assertOwnerOnly()

        ApiKey.setToken(null)

        assertThat(tokenFile.exists()).isFalse()
        assertThat(ApiKey.getToken()).isNull()
    }

    @Test
    fun `a token saved with open permissions is restricted when read or replaced`() {
        directory.createDirectory()
        tokenFile.writeText("old")
        openPermissions()

        assertThat(ApiKey.getToken()).isEqualTo("old")
        assertOwnerOnly()

        openPermissions()
        tokenFile.inputStream().bufferedReader().use { alreadyOpen ->
            ApiKey.setToken("new")
            assertThat(alreadyOpen.readText()).isEqualTo("old")
        }

        assertOwnerOnly()
        assertThat(ApiKey.getToken()).isEqualTo("new")
    }

    private fun openPermissions() {
        directory.setPosixFilePermissions(PosixFilePermissions.fromString("rwxr-xr-x"))
        tokenFile.setPosixFilePermissions(PosixFilePermissions.fromString("rw-r--r--"))
    }

    private fun assertOwnerOnly() {
        assertThat(PosixFilePermissions.toString(directory.getPosixFilePermissions())).isEqualTo("rwx------")
        assertThat(PosixFilePermissions.toString(tokenFile.getPosixFilePermissions())).isEqualTo("rw-------")
    }
}
