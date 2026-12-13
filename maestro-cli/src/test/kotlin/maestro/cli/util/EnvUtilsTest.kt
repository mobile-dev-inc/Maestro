package maestro.cli.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class EnvUtilsTest {

    @Test
    fun `sanitizeGhActionVersion`() {
        assertThat(sanitizeGhActionVersion("4")).isEqualTo("4")
        assertThat(sanitizeGhActionVersion("4.1.2")).isEqualTo("4.1.2")
        assertThat(sanitizeGhActionVersion(" 4 ")).isEqualTo("4")
        assertThat(sanitizeGhActionVersion("4\n")).isEqualTo("4")
        assertThat(sanitizeGhActionVersion(null)).isNull()
        assertThat(sanitizeGhActionVersion("")).isNull()
        assertThat(sanitizeGhActionVersion("   ")).isNull()
        assertThat(sanitizeGhActionVersion("v4\u0000")).isNull()
        assertThat(sanitizeGhActionVersion("4é")).isNull()
        assertThat(sanitizeGhActionVersion("4 5")).isNull()
    }
}
