package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class JvmOptionsTest {

    @Test
    fun `splits on blanks`() {
        assertThat(JvmOptions.splitUnix("-Xmx4g  -Dfoo=bar\t-ea")).containsExactly("-Xmx4g", "-Dfoo=bar", "-ea").inOrder()
        assertThat(JvmOptions.splitWindows("-Xmx4g  -Dfoo=bar\t-ea")).containsExactly("-Xmx4g", "-Dfoo=bar", "-ea").inOrder()
    }

    @Test
    fun `nothing set means no options`() {
        assertThat(JvmOptions.splitUnix("")).isEmpty()
        assertThat(JvmOptions.splitUnix("   ")).isEmpty()
        assertThat(JvmOptions.splitWindows("")).isEmpty()
        assertThat(JvmOptions.splitWindows("   ")).isEmpty()
    }

    @Test
    fun `on Unix quotes and backslashes keep blanks inside an option`() {
        assertThat(JvmOptions.splitUnix("""-Da="x y" '-Db=x y' -Dc=x\ y"""))
            .containsExactly("-Da=x y", "-Db=x y", "-Dc=x y").inOrder()
    }

    @Test
    fun `on Unix one kind of quote is an ordinary character inside the other`() {
        assertThat(JvmOptions.splitUnix("""-Da="it's" '-Db="x"' -Dc=\"x\""""))
            .containsExactly("-Da=it's", "-Db=\"x\"", "-Dc=\"x\"").inOrder()
    }

    @Test
    fun `on Windows double quotes keep blanks inside an option`() {
        assertThat(JvmOptions.splitWindows("""-Da="x y" "-Db=x y""""))
            .containsExactly("-Da=x y", "-Db=x y").inOrder()
    }

    @Test
    fun `on Windows a backslash is part of a path`() {
        assertThat(JvmOptions.splitWindows("""-Djava.io.tmpdir=C:\tmp\maestro -Dp=C:\dir\"""))
            .containsExactly("""-Djava.io.tmpdir=C:\tmp\maestro""", """-Dp=C:\dir\""").inOrder()
    }

    @Test
    fun `on Windows backslashes count in pairs before a quote`() {
        // \" is a quote character, \\" is a backslash and the end of the quoted part
        assertThat(JvmOptions.splitWindows("""-Da=\"x\" "-Db=C:\my dir\\" -Dc=1"""))
            .containsExactly("-Da=\"x\"", """-Db=C:\my dir\""", "-Dc=1").inOrder()
    }

    @Test
    fun `on Windows a single quote is an ordinary character`() {
        assertThat(JvmOptions.splitWindows("'-Da=x' y")).containsExactly("'-Da=x'", "y").inOrder()
    }

    @Test
    fun `reads JAVA_OPTS, then MAESTRO_OPTS`() {
        val environment = mapOf("MAESTRO_OPTS" to "-Dm=1 -Dn=2", "JAVA_OPTS" to "-Xmx4g", "OTHER_OPTS" to "-Dno=1")

        assertThat(JvmOptions.fromEnvironment(environment, windows = false))
            .containsExactly("-Xmx4g", "-Dm=1", "-Dn=2").inOrder()
        assertThat(JvmOptions.fromEnvironment(emptyMap(), windows = false)).isEmpty()
    }

    @Test
    fun `splits the variables as the platform does`() {
        val environment = mapOf("JAVA_OPTS" to """-Dp=C:\tmp""")

        assertThat(JvmOptions.fromEnvironment(environment, windows = true)).containsExactly("""-Dp=C:\tmp""")
        assertThat(JvmOptions.fromEnvironment(environment, windows = false)).containsExactly("-Dp=C:tmp")
    }

    @Test
    fun `the system properties among the options are those -D sets, the last of them for a name`() {
        val options = listOf("-Xmx4g", "-Duser.home=/elsewhere", "-Dflag", "-Dempty=", "-Dwith=a=b", "-Duser.home=/there", "-D", "-D=x", "-ea")

        assertThat(JvmOptions.systemProperties(options))
            .containsExactly("user.home", "/there", "flag", "", "empty", "", "with", "a=b")
    }
}
