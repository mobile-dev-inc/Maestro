package maestro.flowexecutor.maestro3.commands

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.Match
import dev.mobile.devicecore.prototype.api.Ratio
import dev.mobile.devicecore.prototype.api.ScreenPoint
import dev.mobile.devicecore.prototype.api.Selector
import dev.mobile.devicecore.prototype.api.TextSource
import dev.mobile.devicecore.prototype.api.still
import dev.mobile.devicecore.prototype.api.visible
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * What a selector's keys, an element's wait and a point's percentages are in device-core's own types. Every
 * expected value is written with device-core's constructors, never with the functions under test.
 *
 * The order of the parts of an `AnyOf` or an `All` carries no meaning: device-core ranks nothing by it. It is
 * fixed here only because two lists are equal when their order is, and the fake device finds a step's answer
 * by equality.
 */
class ElementsTest {

    @Test
    fun `text is a pattern over the shown text, the label and the placeholder, ignoring case`() {
        assertThat(selector(text = "Login")).isEqualTo(
            Selector.AnyOf(
                listOf(
                    Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.TEXT),
                    Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.LABEL),
                    Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.PLACEHOLDER),
                ),
            ),
        )
    }

    @Test
    fun `visibleText, accessibilityLabel and placeholder are each a pattern over their own source`() {
        assertThat(selector(visibleText = "Login"))
            .isEqualTo(Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.TEXT))
        assertThat(selector(accessibilityLabel = "Login"))
            .isEqualTo(Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.LABEL))
        assertThat(selector(placeholder = "Login"))
            .isEqualTo(Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.PLACEHOLDER))
    }

    @Test
    fun `id is a pattern, ignoring case`() {
        assertThat(selector(id = "submit")).isEqualTo(Selector.Id("submit", Match.PATTERN, ignoreCase = true))
    }

    @Test
    fun `several keys have to match together, as one flat list`() {
        assertThat(selector(visibleText = "Save", accessibilityLabel = "Save changes", id = "save")).isEqualTo(
            Selector.All(
                listOf(
                    Selector.Text("Save", Match.PATTERN, ignoreCase = true, source = TextSource.TEXT),
                    Selector.Text("Save changes", Match.PATTERN, ignoreCase = true, source = TextSource.LABEL),
                    Selector.Id("save", Match.PATTERN, ignoreCase = true),
                ),
            ),
        )
    }

    @Test
    fun `text beside another key is the three sources, together with that key`() {
        assertThat(selector(text = "Save", id = "save")).isEqualTo(
            Selector.All(
                listOf(
                    Selector.AnyOf(
                        listOf(
                            Selector.Text("Save", Match.PATTERN, ignoreCase = true, source = TextSource.TEXT),
                            Selector.Text("Save", Match.PATTERN, ignoreCase = true, source = TextSource.LABEL),
                            Selector.Text("Save", Match.PATTERN, ignoreCase = true, source = TextSource.PLACEHOLDER),
                        ),
                    ),
                    Selector.Id("save", Match.PATTERN, ignoreCase = true),
                ),
            ),
        )
    }

    @Test
    fun `a selector with no key is refused`() {
        assertThrows<IllegalArgumentException> { selector() }
    }

    @Test
    fun `an element waits up to 5000 ms for its selector to be still, unless told otherwise`() {
        val submit = Selector.Id("submit", Match.PATTERN, ignoreCase = true)

        assertThat(element(id = "submit")).isEqualTo(submit.still(withinMs = 5000))
        assertThat(element(id = "submit", timeoutMs = 2000)).isEqualTo(submit.still(withinMs = 2000))
    }

    @Test
    fun `an element that need not be stable waits for its selector to be visible`() {
        val submit = Selector.Id("submit", Match.PATTERN, ignoreCase = true)

        assertThat(element(id = "submit", timeoutMs = 2000, stable = false)).isEqualTo(submit.visible(withinMs = 2000))
    }

    @Test
    fun `a point is a percentage of the way across and a percentage of the way down`() {
        assertThat(point(xPercent = 50.0, yPercent = 25.0)).isEqualTo(ScreenPoint(Ratio(0.5), Ratio(0.25)))
    }
}
