package nl.nielsnotsmurf.cleanui.logic

import nl.nielsnotsmurf.cleanui.model.ExerciseCard
import nl.nielsnotsmurf.cleanui.model.LifterLoad
import nl.nielsnotsmurf.cleanui.model.SetPlan
import nl.nielsnotsmurf.cleanui.model.SetSpec
import nl.nielsnotsmurf.cleanui.model.TrainingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkoutScheduleTest {

    private fun plan(
        planId: String,
        exerciseId: String = planId,
        name: String = exerciseId,
        sets: Int = 3,
        rest: Int = 90,
        lifters: List<String> = listOf("l1"),
        bodyweight: Boolean = false,
        supersetId: String? = null,
        transitionRest: Int = 15,
        roundRest: Int? = null
    ) = SetPlan(
        exercise = ExerciseCard(
            id = exerciseId,
            name = name,
            muscleGroup = "Chest",
            equipment = if (bodyweight) "Bodyweight" else "Bar",
            region = "Chest"
        ),
        mode = TrainingMode.OLD_SCHOOL,
        percentOfOneRepMax = if (bodyweight) 0 else 75,
        sets = List(sets) { SetSpec(reps = 10, restSeconds = rest) },
        loads = lifters.map { LifterLoad(it, List(sets) { if (bodyweight) 0f else 20f }) },
        planId = planId,
        supersetGroupId = supersetId,
        supersetTransitionRestSeconds = transitionRest,
        supersetRoundRestSeconds = roundRest
    )

    @Test
    fun `alternates two exercises set by set with transition and round rest`() {
        val a = plan("s1", "bench", "Bench", sets = 3, rest = 90, supersetId = "ss1", transitionRest = 10, roundRest = 120)
        val b = plan("s2", "pushup", "Push-ups", sets = 3, rest = 90, bodyweight = true, supersetId = "ss1", transitionRest = 10, roundRest = 120)

        val sched = WorkoutSchedule.build(listOf(a, b))
        assertEquals(6, sched.turns.size)
        assertEquals(listOf("s1", "s2", "s1", "s2", "s1", "s2"), sched.turns.map { it.planId })
        assertEquals(listOf(0, 0, 1, 1, 2, 2), sched.turns.map { it.setIndex })
        assertEquals(listOf(10, 120, 10, 120, 10, 0), sched.turns.map { it.restAfterSeconds })
        assertEquals(listOf(true, false, true, false, true, false), sched.turns.map { it.isTransitionRest })
        assertEquals("Superset A · Round 1/3 · 1/2", sched.turns[0].supersetLabel)
        assertEquals("Superset A · Round 1/3 · 2/2", sched.turns[1].supersetLabel)
    }

    @Test
    fun `handles unequal set counts and uses round rest on solo tail sets`() {
        val a = plan("s1", "bench", "Bench", sets = 4, supersetId = "ss1", transitionRest = 0, roundRest = 75)
        val b = plan("s2", "row", "Row", sets = 2, supersetId = "ss1", transitionRest = 0, roundRest = 75)

        val sched = WorkoutSchedule.build(listOf(a, b))
        assertEquals(listOf("s1", "s2", "s1", "s2", "s1", "s1"), sched.turns.map { it.planId })
        assertEquals(listOf(0, 0, 1, 1, 2, 3), sched.turns.map { it.setIndex })
        // Tail transition from A3 -> A4 is a round rest (75s), NOT 0s transition rest.
        assertEquals(0, sched.turns[0].restAfterSeconds)
        assertTrue(sched.turns[0].isTransitionRest)
        assertEquals(75, sched.turns[1].restAfterSeconds)
        assertFalse(sched.turns[1].isTransitionRest)
        assertEquals(75, sched.turns[4].restAfterSeconds)
        assertFalse(sched.turns[4].isTransitionRest)
        assertEquals(0, sched.turns[5].restAfterSeconds)
    }

    @Test
    fun `multi-lifter superset runs exercise-first within each round`() {
        val a = plan("s1", "bench", sets = 2, lifters = listOf("alice", "bob"), supersetId = "ss1", transitionRest = 15, roundRest = 90)
        val b = plan("s2", "row", sets = 2, lifters = listOf("alice", "bob"), supersetId = "ss1", transitionRest = 15, roundRest = 90)

        val sched = WorkoutSchedule.build(listOf(a, b))
        assertEquals(
            listOf("s1:alice", "s1:bob", "s2:alice", "s2:bob", "s1:alice", "s1:bob", "s2:alice", "s2:bob"),
            sched.turns.map { "${it.planId}:${it.lifterId}" }
        )
    }

    @Test
    fun `duplicate exercises preserve distinct planIds and moveBlock treats superset as one block`() {
        val solo1 = plan("slot_1", "bench", sets = 2)
        val ssA = plan("slot_2", "bench", sets = 2, supersetId = "ss1")
        val ssB = plan("slot_3", "pushup", sets = 2, bodyweight = true, supersetId = "ss1")
        val solo2 = plan("slot_4", "curl", sets = 2)

        val sched = WorkoutSchedule.build(listOf(solo1, ssA, ssB, solo2))
        assertEquals(listOf(0, 2, 6), sched.blockStartTurns)
        assertEquals(2, sched.moveBlock(0, +1))
        assertEquals(6, sched.moveBlock(2, +1))
        assertEquals(2, sched.moveBlock(6, -1))
        assertEquals(0, sched.moveBlock(2, -1))
        assertNull(sched.turns[0].supersetGroupId)
        assertEquals("ss1", sched.turns[2].supersetGroupId)
    }

    @Test
    fun `orderBlocksByEquipment never splits a superset block`() {
        val bar = ExerciseCard("bar", "Bench", "Chest", "Bar", region = "Chest")
        val bw = ExerciseCard("bw", "Push-ups", "Chest", "Bodyweight", region = "Chest")
        val handles = ExerciseCard("hdl", "Curl", "Arms", "Handles", region = "Arms")
        val byId = listOf(bar, bw, handles).associateBy { it.id }

        val items = listOf(
            RoutineItem("s1", "bar", supersetGroupId = "ss1"),
            RoutineItem("s2", "bw", supersetGroupId = "ss1"),
            RoutineItem("s3", "hdl"),
            RoutineItem("s4", "bar")
        )
        val ordered = WorkoutBuilder.orderBlocksByEquipment(items, byId)
        assertEquals(listOf("s1", "s2", "s4", "s3"), ordered.map { it.itemId })
    }
}
