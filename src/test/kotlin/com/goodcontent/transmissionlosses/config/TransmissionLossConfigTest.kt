package com.goodcontent.transmissionlosses.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class TransmissionLossConfigTest {
    @Test
    fun returnsDefaultsFromAllTypedAccessors() {
        assertEquals(20, TransmissionLossConfig.recalcCooldownTicksValue())
        assertEquals(true, TransmissionLossConfig.includeEncasedShaftsValue())
        assertEquals(0.05, TransmissionLossConfig.shaftValue())
        assertEquals(0.07, TransmissionLossConfig.encasedShaftValue())
        assertEquals(0.10, TransmissionLossConfig.cogwheelValue())
        assertEquals(0.15, TransmissionLossConfig.largeCogwheelValue())
        assertEquals(0.20, TransmissionLossConfig.gearboxValue())
        assertEquals(0.04, TransmissionLossConfig.beltSegmentValue())
        assertEquals(0.10, TransmissionLossConfig.beltPulleyValue())
        assertEquals(0.12, TransmissionLossConfig.chainDriveValue())
    }

    @Test
    fun appliesMultiplierFallbackAndClampsToMaxWhenConfigured() {
        assertEquals(17, TransmissionLossConfig.valueOrDefault(null, 17))
        assertEquals(2.0, TransmissionLossConfig.speedMultiplier(64f), 1e-9)
        assertEquals(3.0, TransmissionLossConfig.speedMultiplier(1234f), 1e-9)
        for (invalid in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            assertEquals(1.0, TransmissionLossConfig.speedMultiplier(invalid))
        }
    }

    @Test
    fun fallsBackOnlyBeforeTheConfigIsLoadedAndPropagatesUnexpectedFailures() {
        val failure = IllegalStateException("unexpected read failure")
        val throwingReader: () -> String = { throw failure }
        assertEquals("disabled", TransmissionLossConfig.valueOrDefault(false, throwingReader, "disabled"))
        assertEquals("configured", TransmissionLossConfig.valueOrDefault(true, { "configured" }, "disabled"))
        assertSame(failure, assertFailsWith<IllegalStateException> {
            TransmissionLossConfig.valueOrDefault(true, throwingReader, "disabled")
        })
    }

}
