package nl.nielsnotsmurf.cleanui.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import nl.nielsnotsmurf.cleanui.data.CleanUiStore
import nl.nielsnotsmurf.cleanui.data.KeyValueStore
import nl.nielsnotsmurf.cleanui.gateway.TrainerGateway
import nl.nielsnotsmurf.cleanui.logic.WeightAdjustmentChoice
import nl.nielsnotsmurf.cleanui.logic.WorkoutSchedule
import nl.nielsnotsmurf.cleanui.model.CleanSettings
import nl.nielsnotsmurf.cleanui.model.ExerciseCard
import nl.nielsnotsmurf.cleanui.model.ExerciseGuide
import nl.nielsnotsmurf.cleanui.model.HistoryEntry
import nl.nielsnotsmurf.cleanui.model.LastPlan
import nl.nielsnotsmurf.cleanui.model.LedScheme
import nl.nielsnotsmurf.cleanui.model.LiftRecord
import nl.nielsnotsmurf.cleanui.model.Lifter
import nl.nielsnotsmurf.cleanui.model.LivePhase
import nl.nielsnotsmurf.cleanui.model.LiveWorkout
import nl.nielsnotsmurf.cleanui.model.OneRepMax
import nl.nielsnotsmurf.cleanui.model.OneRepMaxSource
import nl.nielsnotsmurf.cleanui.model.SetPlan
import nl.nielsnotsmurf.cleanui.model.TestAnchor
import nl.nielsnotsmurf.cleanui.model.TrainerConnection
import nl.nielsnotsmurf.cleanui.model.TrainingMode
import nl.nielsnotsmurf.cleanui.model.WeightUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemoryKvStore : KeyValueStore {
    private val map = MutableStateFlow<Map<String, Any>>(emptyMap())
    override val data: Flow<Map<String, Any>> get() = map
    override suspend fun edit(block: (MutableMap<String, Any>) -> Unit) {
        val next = map.value.toMutableMap()
        block(next)
        map.value = next
    }
}

private class FakeGateway : TrainerGateway {
    val bench = ExerciseCard("bench", "Bench Press", "Chest", "Bar", region = "Chest")
    val row = ExerciseCard("row", "Seated Row", "Back", "Handles", region = "Back")
    val liveFlow = MutableStateFlow<LiveWorkout?>(null)
    val startedSchedules = mutableListOf<WorkoutSchedule>()
    val upcomingLoadCalls = mutableListOf<Pair<String, Map<String, List<Float>>>>()
    var lastAdjustedWeight: Float? = null

    override val lifters = MutableStateFlow(listOf(Lifter("solo", "Alex", 0xFF2196F3.toInt())))
    override val activeLifterIds = MutableStateFlow(listOf("solo"))
    override fun setActiveLifters(lifterIds: List<String>) { activeLifterIds.value = lifterIds }
    override fun addLifter(name: String, colorArgb: Int) {}
    override fun deleteLifter(lifterId: String) {}
    override val connection = MutableStateFlow<TrainerConnection>(TrainerConnection.Connected("Vitruvian"))
    override val weightUnit = MutableStateFlow(WeightUnit.KG)
    override val exercises = MutableStateFlow(listOf(bench, row))
    override val bestSetsByLifter = MutableStateFlow<Map<String, List<LiftRecord>>>(emptyMap())
    override suspend fun relatedOneRepMaxKg(lifterId: String, exercise: ExerciseCard): Float? = null
    override val defaultReps: Int = 10
    override suspend fun lastPlan(lifterId: String, exercise: ExerciseCard): LastPlan? = null
    override suspend fun toggleFavorite(exerciseId: String) {}
    override suspend fun lastUsedLoadKg(lifterId: String, exercise: ExerciseCard): Float? = null
    override fun startExercise(plan: SetPlan, onStarted: () -> Unit, onFailed: (String) -> Unit) {
        startScheduledWorkout(plan.exercise.name, WorkoutSchedule.build(listOf(plan)), onStarted, onFailed)
    }
    override fun startScheduledWorkout(
        name: String,
        schedule: WorkoutSchedule,
        onStarted: () -> Unit,
        onFailed: (String) -> Unit
    ) {
        startedSchedules += schedule
        onStarted()
    }
    override val liveWorkout: Flow<LiveWorkout?> = liveFlow
    override fun adjustLiveWeight(perCableKg: Float) {
        lastAdjustedWeight = perCableKg
        liveFlow.value = liveFlow.value?.copy(loadKg = perCableKg)
    }
    override fun setUpcomingLoads(planId: String, loadsByLifter: Map<String, List<Float>>) {
        upcomingLoadCalls += planId to loadsByLifter
    }
    override val oneRepMaxTestExercises: List<TestAnchor> = emptyList()
    override suspend fun exerciseGuide(exerciseId: String): ExerciseGuide? = null
    override fun startSingleAttempt(lifterId: String, exercise: ExerciseCard, kg: Float, onStarted: () -> Unit, onFailed: (String) -> Unit) {}
    override val history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    override fun deleteWorkouts(ids: List<String>) {}
    override val settings = MutableStateFlow(CleanSettings())
    override fun updateSettings(transform: (CleanSettings) -> CleanSettings) {}
    override val ledSchemes = emptyList<LedScheme>()
    override fun setLedScheme(index: Int) {}
    override fun switchToClassicUi() {}
}

@OptIn(ExperimentalCoroutinesApi::class)
class CleanViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun soloLifterFallbackTriggersFourOptionWeightDecisionAndIsolatesChoices() = runTest(dispatcher) {
        val gw = FakeGateway()
        val store = CleanUiStore(InMemoryKvStore()) { null }
        store.saveOneRepMax("solo", "bench", OneRepMax(50f, OneRepMaxSource.MANUAL, 1L))
        val vm = CleanViewModel(gw, store)
        advanceUntilIdle()

        // Build a saved routine at 85% -> planned load = 42.5 kg.
        vm.newRoutine()
        advanceUntilIdle()
        vm.addToWorkout(gw.bench)
        vm.setWorkoutPercent(85)
        advanceUntilIdle()
        val routineId = vm.workout.value!!.routineId!!
        val slotId = vm.workout.value!!.items.single().itemId

        var started = false
        vm.startBuiltWorkout { started = true }
        advanceUntilIdle()
        assertTrue(started)

        // Simulate solo Android bug: host emits lifterId = null on Resting screen!
        gw.liveFlow.value = LiveWorkout(
            phase = LivePhase.RESTING,
            exerciseName = "Bench Press",
            exerciseId = "bench",
            planId = slotId,
            loadKg = 42.5f,
            setNumber = 1,
            totalSets = 3,
            lifterId = null,
            mode = TrainingMode.OLD_SCHOOL
        )
        advanceUntilIdle()

        // Adjust load up to 51 kg -> at 85% implied 1RM = 60.0 kg.
        vm.adjustLiveWeight(51f)
        advanceUntilIdle()

        val decision = vm.currentPendingWeightDecision.first { it != null }!!
        assertEquals("solo", decision.lifterId)
        assertEquals(85, decision.effectivePercent)
        assertEquals(60f, decision.impliedOneRepMaxKg)
        assertEquals(routineId, decision.routineId)

        // Choice 1: UPDATE_ONE_REP_MAX updates 1RM only, leaving saved Routine overrides untouched.
        vm.resolveWeightDecision(decision, WeightAdjustmentChoice.UPDATE_ONE_REP_MAX)
        advanceUntilIdle()
        assertEquals(60f, store.exerciseOneRepMaxes.first()["solo"]?.get("bench"))
        assertTrue(store.routines.first().first { it.id == routineId }.overridesKg.isEmpty())

        // Adjust again to 55 kg and pick UPDATE_ROUTINE -> Routine saves override, 1RM stays 60 kg.
        vm.adjustLiveWeight(55f)
        advanceUntilIdle()
        val decision2 = vm.currentPendingWeightDecision.first { it != null }!!
        vm.resolveWeightDecision(decision2, WeightAdjustmentChoice.UPDATE_ROUTINE)
        advanceUntilIdle()
        assertEquals(60f, store.exerciseOneRepMaxes.first()["solo"]?.get("bench"))
        assertEquals(55f, store.routines.first().first { it.id == routineId }.overridesKg["solo::$slotId"])
    }

    @Test
    fun customExercisesCrudDuplicateSlotsAndSupersetLinkingWorkTogether() = runTest(dispatcher) {
        val gw = FakeGateway()
        val store = CleanUiStore(InMemoryKvStore()) { null }
        val vm = CleanViewModel(gw, store)
        advanceUntilIdle()

        var createdCard: ExerciseCard? = null
        val err = vm.addCustomExercise(
            name = "Push-ups",
            isBodyweight = true,
            region = "Chest",
            muscleGroup = "Pecs",
            equipment = emptyList(),
            cableConfig = "DOUBLE",
            onCreated = { createdCard = it }
        )
        assertNull(err)
        advanceUntilIdle()
        assertNotNull(createdCard)
        assertTrue(createdCard!!.isBodyweight)
        assertTrue(createdCard!!.isCustom)

        // Add Bench twice + Push-ups, link Bench #1 with Push-ups into a superset.
        vm.newRoutine()
        advanceUntilIdle()
        vm.addToWorkout(gw.bench)
        vm.addToWorkout(createdCard!!)
        vm.addToWorkout(gw.bench)
        advanceUntilIdle()

        val w1 = vm.workout.value!!
        assertEquals(3, w1.items.size)
        assertEquals(2, w1.items.count { it.exercise.id == "bench" })

        vm.linkSuperset(w1.items[0].itemId, w1.items[1].itemId)
        advanceUntilIdle()

        val w2 = vm.workout.value!!
        assertNotNull(w2.items[0].supersetGroupId)
        assertEquals(w2.items[0].supersetGroupId, w2.items[1].supersetGroupId)
        assertNull(w2.items[2].supersetGroupId)

        // Start workout and verify compiled WorkoutSchedule alternates Bench #1 & Push-ups.
        vm.startBuiltWorkout {}
        advanceUntilIdle()
        val schedule = gw.startedSchedules.last()
        assertEquals(w2.items[0].itemId, schedule.turns[0].planId)
        assertEquals(w2.items[1].itemId, schedule.turns[1].planId)
        assertEquals(w2.items[0].itemId, schedule.turns[2].planId)

        // Delete custom exercise -> pruned from saved routine and superset auto-dissolved.
        vm.deleteCustomExercise(createdCard!!.id)
        advanceUntilIdle()
        val savedRoutine = store.routines.first().single()
        assertEquals(2, savedRoutine.items.size)
        assertTrue(savedRoutine.supersets.isEmpty())
    }
}
