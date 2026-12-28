package nl.nielsnotsmurf.cleanui.logic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WeightAdjustmentTest {

    @Test
    fun `computes implied 1RM using active training percent rounded to 0_5 kg`() {
        assertEquals(50f, WeightAdjustment.impliedOneRepMaxKg(42.5f, 85))
        assertEquals(60f, WeightAdjustment.impliedOneRepMaxKg(45f, 75))
        assertEquals(40f, WeightAdjustment.impliedOneRepMaxKg(34f, 85))
    }

    @Test
    fun `falls back to 75 percent when percent is null or non-positive`() {
        assertEquals(40f, WeightAdjustment.impliedOneRepMaxKg(30f, null))
        assertEquals(40f, WeightAdjustment.impliedOneRepMaxKg(30f, 0))
        assertEquals(40f, WeightAdjustment.impliedOneRepMaxKg(30f, -10))
    }

    @Test
    fun `clamps implied 1RM to valid trainer range`() {
        assertEquals(LoadCalculator.MAX_KG, WeightAdjustment.impliedOneRepMaxKg(95f, 50))
        assertEquals(LoadCalculator.STEP_KG, WeightAdjustment.impliedOneRepMaxKg(0f, 75))
    }

    @Test
    fun `detects meaningful weight changes including 1 lb steps`() {
        assertFalse(WeightAdjustment.isMeaningfullyChanged(20f, 20f))
        assertFalse(WeightAdjustment.isMeaningfullyChanged(20f, 20.1f))
        assertTrue(WeightAdjustment.isMeaningfullyChanged(20f, 20.45359f)) // 1 lb step
        assertTrue(WeightAdjustment.isMeaningfullyChanged(20f, 20.5f))
        assertFalse(WeightAdjustment.isMeaningfullyChanged(20f, 0f))
    }
}
