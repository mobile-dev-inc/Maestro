package maestro.flowexecutor.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class StepIdsTest {

    @Test
    fun `the first step id is step-1`() {
        assertThat(StepIds.of(1)).isEqualTo("step-1")
    }

    @Test
    fun `sequenceOf reads back the sequence number`() {
        for (sequence in listOf(1, 10, 12345)) {
            assertThat(StepIds.sequenceOf(StepIds.of(sequence))).isEqualTo(sequence)
        }
    }

    @Test
    fun `sequenceOf rejects an id that of did not make`() {
        assertThrows<IllegalArgumentException> { StepIds.sequenceOf("nope") }
        assertThrows<IllegalArgumentException> { StepIds.sequenceOf("step-x") }
    }

    @Test
    fun `a sequence number below one is rejected`() {
        assertThrows<IllegalArgumentException> { StepIds.of(0) }
    }
}
