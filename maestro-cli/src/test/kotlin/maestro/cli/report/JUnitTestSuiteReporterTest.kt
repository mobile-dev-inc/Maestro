package maestro.cli.report

import com.google.common.truth.Truth.assertThat
import maestro.cli.model.TestExecutionSummary
import okio.Buffer
import org.junit.jupiter.api.Test

class JUnitTestSuiteReporterTest : TestSuiteReporterTest() {

    @Test
    fun `only the failed testcase gets its screenshot alongside user properties`() {
        val suite = testSuccessWithError.suites.single()
        val (passed, failed) = suite.flows
        val flow = failed.copy(
            name = passed.name,
            properties = mapOf("attachment" to "my-log.txt"),
            failure = TestExecutionSummary.Failure("Error message", "artifacts/A & B/screenshots/step-002.png"),
        )
        val summary = testSuccessWithError.copy(suites = listOf(suite.copy(flows = listOf(passed, flow))))
        val sink = Buffer()

        JUnitTestSuiteReporter.xml().report(summary, sink)

        val xml = sink.readUtf8()
        assertThat(xml.substringBefore("status=\"ERROR\"")).doesNotContain("attachment")
        assertThat(xml).contains("""<property name="attachment" value="my-log.txt"/>""")
        assertThat(xml).contains("""<property name="attachment" value="artifacts/A &amp; B/screenshots/step-002.png"/>""")
        assertThat(xml).contains("<failure>Error message</failure>")
    }

    @Test
    fun `XML - Test passed`() {
        // Given
        val testee = JUnitTestSuiteReporter.xml(zoneId = testZoneId)
        val sink = Buffer()

        // When
        testee.report(
            summary = testSuccessWithWarning,
            out = sink
        )
        val resultStr = sink.readUtf8()

        // Then
        assertThat(resultStr).isEqualTo(
            """
                <?xml version='1.0' encoding='UTF-8'?>
                <testsuites>
                  <testsuite name="Test Suite" device="iPhone 15" tests="2" failures="0" time="1915.947" timestamp="$nowAsIso">
                    <testcase id="Flow A" name="Flow A" classname="Flow A" file=".maestro/flow_a.yaml" time="421.573" timestamp="$nowPlus1AsIso" status="SUCCESS"/>
                    <testcase id="Flow B" name="Flow B" classname="Flow B" file=".maestro/sub/flow_b.yaml" time="1494.749" timestamp="$nowPlus2AsIso" status="WARNING"/>
                  </testsuite>
                </testsuites>

            """.trimIndent()
        )
    }

    @Test
    fun `XML - Test failed`() {
        // Given
        val testee = JUnitTestSuiteReporter.xml(zoneId = testZoneId)
        val sink = Buffer()

        // When
        testee.report(
            summary = testSuccessWithError,
            out = sink
        )
        val resultStr = sink.readUtf8()

        // Then
        assertThat(resultStr).isEqualTo(
            """
                <?xml version='1.0' encoding='UTF-8'?>
                <testsuites>
                  <testsuite name="Test Suite" tests="2" failures="1" time="552.743" timestamp="$nowAsIso">
                    <testcase id="Flow A" name="Flow A" classname="Flow A" file=".maestro/flow_a.yaml" time="421.573" timestamp="$nowPlus1AsIso" status="SUCCESS"/>
                    <testcase id="Flow B" name="Flow B" classname="Flow B" file=".maestro/sub/flow_b.yaml" time="131.846" timestamp="$nowPlus2AsIso" status="ERROR">
                      <failure>Error message</failure>
                    </testcase>
                  </testsuite>
                </testsuites>

            """.trimIndent()
        )
    }

    @Test
    fun `XML - Custom test suite name is used when present`() {
        // Given
        val testee = JUnitTestSuiteReporter.xml("Custom test suite name", zoneId = testZoneId)
        val sink = Buffer()

        // When
        testee.report(
            summary = testSuccessWithWarning,
            out = sink
        )
        val resultStr = sink.readUtf8()

        // Then
        assertThat(resultStr).isEqualTo(
            """
                <?xml version='1.0' encoding='UTF-8'?>
                <testsuites>
                  <testsuite name="Custom test suite name" device="iPhone 15" tests="2" failures="0" time="1915.947" timestamp="$nowAsIso">
                    <testcase id="Flow A" name="Flow A" classname="Flow A" file=".maestro/flow_a.yaml" time="421.573" timestamp="$nowPlus1AsIso" status="SUCCESS"/>
                    <testcase id="Flow B" name="Flow B" classname="Flow B" file=".maestro/sub/flow_b.yaml" time="1494.749" timestamp="$nowPlus2AsIso" status="WARNING"/>
                  </testsuite>
                </testsuites>

            """.trimIndent()
        )
    }

    @Test
    fun `XML - Tags and properties are included in output`() {
        // Given
        val testee = JUnitTestSuiteReporter.xml(zoneId = testZoneId)
        val sink = Buffer()

        // When
        testee.report(
            summary = testWithTagsAndProperties,
            out = sink
        )
        val resultStr = sink.readUtf8()

        // Then
        assertThat(resultStr).isEqualTo(
            """
                <?xml version='1.0' encoding='UTF-8'?>
                <testsuites>
                  <testsuite name="Test Suite" tests="2" failures="0" time="6.0" timestamp="$nowAsIso">
                    <testcase id="Login Flow" name="Login Flow" classname="Login Flow" file=".maestro/auth/login.yaml" time="2.5" timestamp="$nowPlus1AsIso" status="SUCCESS">
                      <properties>
                        <property name="testCaseId" value="TC-001"/>
                        <property name="xray-test-key" value="PROJ-123"/>
                        <property name="priority" value="P0"/>
                        <property name="tags" value="smoke, critical, auth"/>
                      </properties>
                    </testcase>
                    <testcase id="Checkout Flow" name="Checkout Flow" classname="Checkout Flow" file=".maestro/checkout.yaml" time="3.5" timestamp="$nowPlus2AsIso" status="SUCCESS">
                      <properties>
                        <property name="testCaseId" value="TC-002"/>
                        <property name="testrail-case-id" value="C456"/>
                        <property name="tags" value="regression, e2e"/>
                      </properties>
                    </testcase>
                  </testsuite>
                </testsuites>

            """.trimIndent()
        )
    }

    @Test
    fun `XML - file attribute is omitted when filePath is null`() {
        // Given
        val testee = JUnitTestSuiteReporter.xml(zoneId = testZoneId)
        val sink = Buffer()

        // When
        testee.report(
            summary = testSuccessWithoutFilePath,
            out = sink
        )
        val resultStr = sink.readUtf8()

        // Then
        assertThat(resultStr).isEqualTo(
            """
                <?xml version='1.0' encoding='UTF-8'?>
                <testsuites>
                  <testsuite name="Test Suite" device="iPhone 15" tests="1" failures="0" time="1.0" timestamp="$nowAsIso">
                    <testcase id="Cloud Flow" name="Cloud Flow" classname="Cloud Flow" time="1.0" timestamp="$nowPlus1AsIso" status="SUCCESS"/>
                  </testsuite>
                </testsuites>

            """.trimIndent()
        )
    }

    @Test
    fun `XML - Cloud upload and run metadata are included`() {
        // Given
        val testee = JUnitTestSuiteReporter.xml(zoneId = testZoneId)
        val sink = Buffer()

        // When
        testee.report(
            summary = testWithCloudMetadata,
            out = sink
        )
        val resultStr = sink.readUtf8()

        // Then
        assertThat(resultStr).isEqualTo(
            """
                <?xml version='1.0' encoding='UTF-8'?>
                <testsuites>
                  <testsuite name="Test Suite" device="iPhone 15" tests="1" failures="0" time="2.5" timestamp="$nowAsIso">
                    <properties>
                      <property name="cloud.uploadId" value="abc123"/>
                      <property name="cloud.url" value="https://app.maestro.dev/project/proj_1/maestro-test/app/app_1/upload/abc123"/>
                    </properties>
                    <testcase id="Login Flow" name="Login Flow" classname="Login Flow" file=".maestro/auth/login.yaml" time="2.5" timestamp="$nowPlus1AsIso" status="SUCCESS">
                      <properties>
                        <property name="cloud.runId" value="run-987"/>
                        <property name="cloud.runUrl" value="https://app.maestro.dev/project/proj_1/maestro-test/flow/run-987"/>
                      </properties>
                    </testcase>
                  </testsuite>
                </testsuites>

            """.trimIndent()
        )
    }

    @Test
    fun `XML - Custom id and classname are used when present`() {
        // Given
        val testee = JUnitTestSuiteReporter.xml(zoneId = testZoneId)
        val sink = Buffer()

        // When
        testee.report(
            summary = testWithCustomIdAndClassname,
            out = sink
        )
        val resultStr = sink.readUtf8()

        // Then
        assertThat(resultStr).isEqualTo(
            """
                <?xml version='1.0' encoding='UTF-8'?>
                <testsuites>
                  <testsuite name="Test Suite" tests="2" failures="0" time="6.0" timestamp="$nowAsIso">
                    <testcase id="TC-LOGIN-001" name="Login Flow" classname="com.example.tests.LoginTest" time="2.5" timestamp="$nowPlus1AsIso" status="SUCCESS"/>
                    <testcase id="Checkout Flow" name="Checkout Flow" classname="Checkout Flow" time="3.5" timestamp="$nowPlus2AsIso" status="SUCCESS"/>
                  </testsuite>
                </testsuites>

            """.trimIndent()
        )
    }

}
