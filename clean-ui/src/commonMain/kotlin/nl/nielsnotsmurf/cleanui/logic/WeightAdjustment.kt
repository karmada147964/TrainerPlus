package nl.nielsnotsmurf.cleanui.logic

import kotlin.math.abs

/** Explicit choices shown when the lifter adjusts weight away from the planned load. */
enum class WeightAdjustmentChoice {
    UPDATE_ONE_REP_MAX,
    UPDATE_ROUTINE,
    BOTH,
    CONTINUE_SESSION_ONLY
}

/** Pending manual weight adjustment for a specific workout slot and lifter. */
data class PendingWeightDecision(
    val planId: String,
    val exerciseId: String,
    val exerciseName: String,
    val lifterId: String,
    val plannedKg: Float,
    val adjustedKg: Float,
    val effectivePercent: Int,
    val impliedOneRepMaxKg: Float,
    val routineId: String?,
    val routineName: String?,
    val resolved: Boolean = false
)

object WeightAdjustment {
    /** Fallback training % when a workout has no explicit % set. */
    const val FALLBACK_PERCENT = 75

    /** Half of 0.5 kg step minus margin so even 1 lb (0.4536 kg) nudges register cleanly. */
    private const val EPSILON_KG = 0.2f

    /**
     * Computes implied 1RM from a manually adjusted weight: `adjustedKg / (effectivePercent / 100f)`,
     * falling back to [FALLBACK_PERCENT] (75%) when [effectivePercent] is null or non-positive,
     * rounded to [LoadCalculator.STEP_KG] and clamped to trainer bounds.
     */
    fun impliedOneRepMaxKg(adjustedKg: Float, effectivePercent: Int?): Float {
        if (adjustedKg <= 0f) return LoadCalculator.STEP_KG
        val pct = effectivePercent?.takeIf { it in 1..100 } ?: FALLBACK_PERCENT
        val raw = adjustedKg / (pct / 100f)
        return LoadCalculator.roundToStep(raw).coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG)
    }

    /** True when [adjustedKg] differs meaningfully from [plannedKg]. */
    fun isMeaningfullyChanged(plannedKg: Float, adjustedKg: Float): Boolean =
        adjustedKg > 0f && abs(adjustedKg - plannedKg) >= EPSILON_KG
}
