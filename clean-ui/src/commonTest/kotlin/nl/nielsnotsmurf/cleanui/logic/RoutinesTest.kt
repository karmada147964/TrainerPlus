package nl.nielsnotsmurf.cleanui.logic

import nl.nielsnotsmurf.cleanui.model.TrainingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoutinesTest {

    private val r = Routine(
        id = "r1", name = "Push", exerciseIds = listOf("a", "b"), percent = 60, reps = 10,
        overridesKg = mapOf("me::a" to 30f), progression = Progression.ALL_REPS, stepPercent = 5,
        lastRaisedAt = 0L, note = "Raised", mode = TrainingMode.TUT,
        perExercise = mapOf("b" to ExerciseSettings(mode = TrainingMode.ECHO, sets = 4, reps = 6, amrap = false)),
        amrap = true
    )

    @Test
    fun `round trips through json`() {
        assertEquals(listOf(r), Routines.decode(Routines.encode(listOf(r))))
        assertEquals(emptyList(), Routines.decode("not json"))
    }

    @Test
    fun `amrap follows the routine unless the exercise has its own`() {
        assertTrue(Routines.amrapFor(r.amrap, r.perExercise, "a"))
        assertFalse(Routines.amrapFor(r.amrap, r.perExercise, "b"))
    }

    @Test
    fun `raise moves the percent and hand-set loads together`() {
        val up = Routines.raise(r, 1, now = 5L)
        assertEquals(65, up.percent)
        assertEquals(32.5f, up.overridesKg["me::a"])
        assertEquals(5L, up.lastRaisedAt)
        assertEquals(100, Routines.raise(r.copy(percent = 98), 1, 0L).percent)
    }

    @Test
    fun `all reps progression needs every set at target`() {
        assertTrue(Routines.earnsStep(r, 0L, listOf(10, 12, 10, 10), expectedSets = 4))
        assertFalse(Routines.earnsStep(r, 0L, listOf(10, 9, 10, 10), expectedSets = 4))
        assertFalse(Routines.earnsStep(r, 0L, listOf(10, 10), expectedSets = 4))
    }

    @Test
    fun `weekly progression waits the chosen weeks`() {
        val w = r.copy(progression = Progression.WEEKS, everyWeeks = 2, lastRaisedAt = 0L)
        assertFalse(Routines.earnsStep(w, Routines.WEEK_MS, emptyList(), 0))
        assertTrue(Routines.earnsStep(w, 2 * Routines.WEEK_MS, emptyList(), 0))
        assertFalse(Routines.earnsStep(w.copy(progression = Progression.OFF), 9 * Routines.WEEK_MS, emptyList(), 0))
    }

    @Test
    fun `per exercise targets decide all reps progression`() {
        assertTrue(Routines.earnsStep(r, 0L, listOf(10, 6), expectedSets = 2, targets = listOf(10, 6)))
        assertFalse(Routines.earnsStep(r, 0L, listOf(10, 5), expectedSets = 2, targets = listOf(10, 6)))
        assertEquals(TrainingMode.ECHO, Routines.modeFor(r.mode, r.perExercise, "b"))
        assertEquals(TrainingMode.TUT, Routines.modeFor(r.mode, r.perExercise, "a"))
        assertEquals(4, Routines.setsFor(r.sets, r.perExercise, "b"))
    }

    @Test
    fun `a raise waiting for confirmation survives saving`() {
        val raised = r.copy(percent = 62, raisedFrom = 60)
        assertEquals(listOf(raised), Routines.decode(Routines.encode(listOf(raised))))
    }

    @Test
    fun `v2 routine with duplicates supersets and timed sets round trips cleanly`() {
        val items = listOf(
            RoutineItem("slot1", "bench", "Bench Press", ExerciseSettings(sets = 4, reps = 8), supersetGroupId = "ss1"),
            RoutineItem("slot2", "custom_pushup", "Push-ups", ExerciseSettings(durationSeconds = 45), supersetGroupId = "ss1"),
            RoutineItem("slot3", "bench", "Bench Press", ExerciseSettings(sets = 2, reps = 12))
        )
        val v2 = Routine(
            id = "r2",
            name = "Superset Push",
            exerciseIds = listOf("bench", "custom_pushup", "bench"),
            percent = 75,
            overridesKg = mapOf("me::slot1" to 40f, "me::slot3" to 30f),
            items = items,
            supersets = mapOf("ss1" to SupersetConfig("ss1", transitionRestSeconds = 0, roundRestSeconds = 120))
        )
        val decoded = Routines.decode(Routines.encode(listOf(v2))).single()
        assertEquals(3, decoded.items.size)
        assertEquals(listOf("slot1", "slot2", "slot3"), decoded.items.map { it.itemId })
        assertEquals(45, decoded.items[1].settings.durationSeconds)
        assertEquals(0, decoded.supersets["ss1"]?.transitionRestSeconds)
        assertEquals(120, decoded.supersets["ss1"]?.roundRestSeconds)
        assertEquals(40f, decoded.overridesKg["me::slot1"])
        assertEquals(30f, decoded.overridesKg["me::slot3"])
    }

    @Test
    fun `pruneExercise removes deleted custom exercise and dissolves singleton superset`() {
        val v2 = Routine(
            id = "r2",
            name = "Mixed",
            exerciseIds = listOf("bench", "custom_1"),
            overridesKg = mapOf("me::s1" to 35f, "me::s2" to 10f),
            items = listOf(
                RoutineItem("s1", "bench", supersetGroupId = "ss1"),
                RoutineItem("s2", "custom_1", supersetGroupId = "ss1")
            ),
            supersets = mapOf("ss1" to SupersetConfig("ss1"))
        )
        val pruned = Routines.pruneExercise(v2, "custom_1")
        assertEquals(listOf("s1"), pruned.items.map { it.itemId })
        assertEquals(null, pruned.items.single().supersetGroupId)
        assertTrue(pruned.supersets.isEmpty())
        assertEquals(mapOf("me::s1" to 35f), pruned.overridesKg)
    }

    @Test
    fun `timed sets with target 0 never block ALL_REPS progression`() {
        assertTrue(Routines.earnsStep(r, 0L, listOf(10, 0), expectedSets = 2, targets = listOf(10, 0)))
        assertFalse(Routines.earnsStep(r, 0L, listOf(9, 0), expectedSets = 2, targets = listOf(10, 0)))
    }

    @Test
    fun `remapLifters remaps overrides without corrupting routine name or note`() {
        val tricky = r.copy(name = "me::Push Day", note = "me::note")
        val remappedJson = Routines.remapLifters(Routines.encode(listOf(tricky)), mapOf("me" to "other"))
        val decoded = Routines.decode(remappedJson).single()
        assertEquals("me::Push Day", decoded.name)
        assertEquals("me::note", decoded.note)
        assertEquals(30f, decoded.overridesKg["other::a"])
        assertEquals(null, decoded.overridesKg["me::a"])
    }
}
