package maestro.cli.analytics

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class UtmSourceTest {

    @ParameterizedTest
    @MethodSource("cases")
    fun `parses utm sources`(raw: String?, expected: String?) {
        assertThat(parseUtmSource(raw)).isEqualTo(expected)
    }

    companion object {
        @JvmStatic
        fun cases() = listOf(
            Arguments.of("droidcon", "droidcon"),
            Arguments.of("User_42", "user_42"),
            Arguments.of(" Quora ", "quora"),
            Arguments.of(null, null),
            Arguments.of("", null),
            Arguments.of("a b", null),
            Arguments.of("x@y.com", null),
            Arguments.of("/tmp/x", null),
            Arguments.of("a".repeat(65), null),
        )
    }
}
