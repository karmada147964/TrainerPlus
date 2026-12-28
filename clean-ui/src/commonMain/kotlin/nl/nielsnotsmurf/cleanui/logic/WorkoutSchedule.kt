package nl.nielsnotsmurf.cleanui.logic

import nl.nielsnotsmurf.cleanui.model.SetPlan

/**
 * One scheduled set execution for one lifter.
 * Both Android (:app) and Web (:web-app) execute the exact same flat [WorkoutSchedule.turns] list,
 * guaranteeing identical behavior for standalone sets, duplicate exercises, mixed cable+bodyweight
 * supersets, unequal set counts, multi-lifter rotation, and live navigation.
 */
data class ScheduledTurn(
    val turnIndex: Int,
    val blockIndex: Int,
    val planIndex: Int,
    val planId: String,
    val exerciseId: String,
    val setIndex: Int,
    val totalSetsForExercise: Int,
    val lifterId: String,
    val supersetGroupId: String?,
    val supersetLabel: String?,
    val restAfterSeconds: Int,
    val isTransitionRest: Boolean
)

data class WorkoutSchedule(
    val plans: List<SetPlan>,
    val turns: List<ScheduledTurn>,
    val blockStartTurns: List<Int>
) {
    /** Steps [delta] turns forward or back across exercises/supersets; [turns.size] means workout finished. */
    fun nextTurn(currentTurn: Int, delta: Int): Int =
        (currentTurn + delta).coerceIn(0, turns.size)

    /** Jumps [delta] blocks forward or back (a superset counts as one block). */
    fun moveBlock(currentTurn: Int, delta: Int): Int {
        if (blockStartTurns.isEmpty()) return 0
        val currentBlock = turns.getOrNull(currentTurn)?.blockIndex ?: blockStartTurns.lastIndex
        val targetBlock = (currentBlock + delta).coerceIn(0, blockStartTurns.lastIndex)
        return blockStartTurns[targetBlock]
    }

    companion object {
        private data class IndexedPlan(val planIndex: Int, val plan: SetPlan)

        private data class RawTurn(
            val blockIndex: Int,
            val planIndex: Int,
            val plan: SetPlan,
            val setIndex: Int,
            val lifterId: String,
            val supersetGroupId: String?,
            val supersetLabel: String?
        )

        /**
         * Compiles [plans] into a deterministic flat turn sequence.
         *
         * Contiguous plans sharing the same non-null [SetPlan.supersetGroupId] (size >= 2) form a
         * superset block. Within each round of a superset:
         * - Exercises with fewer sets are skipped once finished (unequal set counts).
         * - For multiple lifters, all lifters complete Exercise A before moving to Exercise B
         *   (cutting hardware attachment swaps on a single Vitruvian platform).
         * - Transition rest applies within a round; round rest applies after completing a round
         *   (including unequal-set tail rounds where only 1 exercise remains).
         */
        fun build(plans: List<SetPlan>): WorkoutSchedule {
            if (plans.isEmpty()) return WorkoutSchedule(emptyList(), emptyList(), emptyList())

            // Partition into contiguous blocks.
            val blocks = mutableListOf<Pair<String?, List<IndexedPlan>>>()
            var i = 0
            while (i < plans.size) {
                val g = plans[i].supersetGroupId
                if (g == null) {
                    blocks += null to listOf(IndexedPlan(i, plans[i]))
                    i++
                } else {
                    val start = i
                    while (i < plans.size && plans[i].supersetGroupId == g) i++
                    val members = (start until i).map { IndexedPlan(it, plans[it]) }
                    if (members.size >= 2) {
                        blocks += g to members
                    } else {
                        // Singleton superset degrades cleanly to standalone.
                        blocks += null to members
                    }
                }
            }

            val raw = mutableListOf<RawTurn>()
            val blockStarts = mutableListOf<Int>()
            var supersetCounter = 0

            blocks.forEachIndexed { blockIndex, (groupId, members) ->
                blockStarts += raw.size
                if (groupId == null) {
                    val m = members.single()
                    val lifters = lifterOrder(m.plan)
                    for (setIdx in m.plan.sets.indices) {
                        for (lifterId in lifters) {
                            raw += RawTurn(
                                blockIndex = blockIndex,
                                planIndex = m.planIndex,
                                plan = m.plan,
                                setIndex = setIdx,
                                lifterId = lifterId,
                                supersetGroupId = null,
                                supersetLabel = null
                            )
                        }
                    }
                } else {
                    val letter = ('A' + (supersetCounter++ % 26))
                    val maxRounds = members.maxOf { it.plan.sets.size }
                    for (round in 0 until maxRounds) {
                        val active = members.filter { round < it.plan.sets.size }
                        active.forEachIndexed { pos, m ->
                            val label = "Superset $letter · Round ${round + 1}/$maxRounds · ${pos + 1}/${active.size}"
                            val lifters = lifterOrder(m.plan)
                            for (lifterId in lifters) {
                                raw += RawTurn(
                                    blockIndex = blockIndex,
                                    planIndex = m.planIndex,
                                    plan = m.plan,
                                    setIndex = round,
                                    lifterId = lifterId,
                                    supersetGroupId = groupId,
                                    supersetLabel = label
                                )
                            }
                        }
                    }
                }
            }

            val turns = raw.mapIndexed { idx, cur ->
                val next = raw.getOrNull(idx + 1)
                val setRest = cur.plan.sets.getOrNull(cur.setIndex)?.restSeconds ?: 90
                val (restAfter, isTransition) = when {
                    next == null -> 0 to false
                    cur.supersetGroupId != null && cur.blockIndex == next.blockIndex && cur.setIndex == next.setIndex ->
                        cur.plan.supersetTransitionRestSeconds.coerceIn(0, 60) to true
                    cur.supersetGroupId != null && cur.blockIndex == next.blockIndex && next.setIndex > cur.setIndex ->
                        (cur.plan.supersetRoundRestSeconds ?: setRest).coerceIn(0, 600) to false
                    cur.supersetGroupId != null ->
                        (cur.plan.supersetRoundRestSeconds ?: setRest).coerceIn(0, 600) to false
                    else -> setRest.coerceIn(0, 600) to false
                }
                ScheduledTurn(
                    turnIndex = idx,
                    blockIndex = cur.blockIndex,
                    planIndex = cur.planIndex,
                    planId = cur.plan.planId,
                    exerciseId = cur.plan.exercise.id,
                    setIndex = cur.setIndex,
                    totalSetsForExercise = cur.plan.sets.size,
                    lifterId = cur.lifterId,
                    supersetGroupId = cur.supersetGroupId,
                    supersetLabel = cur.supersetLabel,
                    restAfterSeconds = restAfter,
                    isTransitionRest = isTransition
                )
            }

            return WorkoutSchedule(plans = plans, turns = turns, blockStartTurns = blockStarts)
        }

        private fun lifterOrder(plan: SetPlan): List<String> =
            plan.loads.map { it.lifterId }.ifEmpty { listOf("") }
    }
}
