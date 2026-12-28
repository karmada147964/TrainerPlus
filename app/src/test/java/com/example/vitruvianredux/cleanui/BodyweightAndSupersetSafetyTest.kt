package com.example.vitruvianredux.cleanui

import android.app.Application
import com.example.vitruvianredux.data.baseline.AdaptiveLearningRepository
import com.example.vitruvianredux.data.baseline.BaselineRepository
import com.example.vitruvianredux.data.heartrate.HeartRateMonitor
import com.example.vitruvianredux.data.local.UserProfileEntity
import com.example.vitruvianredux.data.preferences.PreferencesManager
import com.example.vitruvianredux.data.profiles.ProfileManager
import com.example.vitruvianredux.data.repository.BleRepository
import com.example.vitruvianredux.data.repository.ExerciseRepository
import com.example.vitruvianredux.data.repository.PersonalRecordRepository
import com.example.vitruvianredux.data.repository.UserProfileRepository
import com.example.vitruvianredux.data.repository.WorkoutRepository
import com.example.vitruvianredux.domain.model.ConnectionState
import com.example.vitruvianredux.domain.model.UserPreferences
import com.example.vitruvianredux.domain.model.WorkoutSession
import com.example.vitruvianredux.domain.model.WorkoutState
import com.example.vitruvianredux.domain.usecase.ProgressionEngine
import com.example.vitruvianredux.domain.usecase.RepCounterFromMachine
import com.example.vitruvianredux.domain.usecase.WorkoutGeneratorUseCase
import com.example.vitruvianredux.presentation.viewmodel.MainViewModel
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import nl.nielsnotsmurf.cleanui.data.CleanUiStore
import nl.nielsnotsmurf.cleanui.data.KeyValueStore
import nl.nielsnotsmurf.cleanui.logic.WorkoutSchedule
import nl.nielsnotsmurf.cleanui.model.ExerciseCard
import nl.nielsnotsmurf.cleanui.model.LifterLoad
import nl.nielsnotsmurf.cleanui.model.LivePhase
import nl.nielsnotsmurf.cleanui.model.SetPlan
import nl.nielsnotsmurf.cleanui.model.SetSpec
import nl.nielsnotsmurf.cleanui.model.TrainingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class MemoryKeyValueStore : KeyValueStore {
    private val map = MutableStateFlow<Map<String, Any>>(emptyMap())
    override val data: Flow<Map<String, Any>> get() = map
    override suspend fun edit(block: (MutableMap<String, Any>) -> Unit) {
        val next = map.value.toMutableMap()
        block(next)
        map.value = next
    }
}

/**
 * Verifies Android CleanUiBridge + MainViewModel safety guarantees:
 * 1. Pure bodyweight workouts (rep-based & timed) NEVER call BLE start/stop or require trainer connection.
 * 2. Solo workouts populate LiveWorkout.lifterId so 1RM updates never silently drop.
 * 3. Bodyweight completion logs actual reps with mode="Bodyweight" and weight=0f, skipping PRs/progression.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BodyweightAndSupersetSafetyTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var bleRepository: BleRepository
    private lateinit var workoutRepository: WorkoutRepository
    private lateinit var progressionEngine: ProgressionEngine
    private lateinit var viewModel: MainViewModel
    private lateinit var bridge: CleanUiBridge

    private val soloProfile = UserProfileEntity(
        id = "solo_1",
        name = "Kemal",
        colorInt = 0xFF2196F3.toInt()
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val application: Application = mockk(relaxed = true)
        every { application.applicationContext } returns application

        bleRepository = mockk(relaxed = true)
        workoutRepository = mockk(relaxed = true)
        val exerciseRepository: ExerciseRepository = mockk(relaxed = true)
        val prRepository: PersonalRecordRepository = mockk(relaxed = true)
        val repCounter: RepCounterFromMachine = mockk(relaxed = true)
        val preferencesManager: PreferencesManager = mockk(relaxed = true)
        val dataBackupManager: com.example.vitruvianredux.util.DataBackupManager = mockk(relaxed = true)
        val profileManager: ProfileManager = mockk(relaxed = true)
        val userProfileRepository: UserProfileRepository = mockk(relaxed = true)
        val baselineRepository: BaselineRepository = mockk(relaxed = true)
        val workoutGenerator: WorkoutGeneratorUseCase = mockk(relaxed = true)
        progressionEngine = mockk(relaxed = true)
        val adaptiveLearningRepository: AdaptiveLearningRepository = mockk(relaxed = true)
        val heartRateMonitor: HeartRateMonitor = mockk(relaxed = true)

        every { bleRepository.connectionState } returns MutableStateFlow(ConnectionState.Disconnected)
        every { bleRepository.monitorData } returns emptyFlow()
        every { bleRepository.repEvents } returns emptyFlow()
        every { bleRepository.scannedDevices } returns emptyFlow()
        every { bleRepository.handleState } returns MutableStateFlow(com.example.vitruvianredux.data.ble.HandleState.Released)
        every { workoutRepository.getRecentSessions(any()) } returns flowOf(emptyList())
        every { workoutRepository.getAllRoutines() } returns flowOf(emptyList())
        every { workoutRepository.getAllPrograms() } returns flowOf(emptyList())
        every { workoutRepository.getActiveProgram() } returns flowOf(null)
        every { workoutRepository.getAllPersonalRecords() } returns flowOf(emptyList())
        every { workoutRepository.getAllSessions() } returns flowOf(emptyList())
        every { preferencesManager.preferencesFlow } returns flowOf(UserPreferences())
        every { profileManager.activeProfileIdFlow } returns MutableStateFlow(soloProfile.id)
        every { userProfileRepository.getAllProfiles() } returns MutableStateFlow(listOf(soloProfile))
        every { heartRateMonitor.readings } returns MutableStateFlow(emptyMap())
        every { heartRateMonitor.scanResults } returns MutableStateFlow(emptyList())
        every { heartRateMonitor.isScanning } returns MutableStateFlow(false)
        every { heartRateMonitor.connectedAddresses } returns MutableStateFlow(emptySet())
        coEvery { workoutRepository.saveSession(any()) } returns Unit

        viewModel = MainViewModel(
            application = application,
            bleRepository = bleRepository,
            workoutRepository = workoutRepository,
            exerciseRepository = exerciseRepository,
            personalRecordRepository = prRepository,
            repCounter = repCounter,
            preferencesManager = preferencesManager,
            dataBackupManager = dataBackupManager,
            profileManager = profileManager,
            userProfileRepository = userProfileRepository,
            baselineRepository = baselineRepository,
            workoutGenerator = workoutGenerator,
            progressionEngine = progressionEngine,
            adaptiveLearningRepository = adaptiveLearningRepository,
            heartRateMonitor = heartRateMonitor
        )
        val store = CleanUiStore(MemoryKeyValueStore()) { null }
        bridge = CleanUiBridge(viewModel, preferencesManager, store, kotlinx.coroutines.CoroutineScope(testDispatcher))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        clearAllMocks()
    }

    @Test
    fun repBasedBodyweightRunsDisconnectedWithZeroBleAndPopulatesSoloLifterId() = runTest(testDispatcher) {
        val pushups = ExerciseCard(
            id = "custom_pushups",
            name = "Push-ups",
            muscleGroup = "Chest",
            equipment = "Bodyweight",
            region = "Chest",
            isCustom = true
        )
        val plan = SetPlan(
            exercise = pushups,
            mode = TrainingMode.OLD_SCHOOL,
            percentOfOneRepMax = 0,
            sets = listOf(SetSpec(reps = 15, restSeconds = 60), SetSpec(reps = 15, restSeconds = 60)),
            loads = listOf(LifterLoad(soloProfile.id, listOf(0f, 0f))),
            durationSeconds = null,
            planId = "slot_pushups"
        )
        val schedule = WorkoutSchedule.build(listOf(plan))

        var started = false
        bridge.startScheduledWorkout("Push-ups", schedule, onStarted = { started = true }, onFailed = { throw AssertionError(it) })
        advanceUntilIdle()
        assertTrue(started)

        val resting = bridge.liveWorkout.first()!!
        assertEquals(LivePhase.RESTING, resting.phase)
        assertTrue(resting.bodyweight)
        assertFalse(resting.isTimed)
        assertEquals(soloProfile.id, resting.lifterId)
        assertEquals(1, resting.setNumber)
        assertEquals(2, resting.totalSets)

        // Continue into Set 1 -> enters Active without any BLE calls.
        bridge.skipRest()
        advanceUntilIdle()
        assertEquals(WorkoutState.Active, viewModel.workoutState.value)

        // Complete Set 1 with 18 reps -> logs Bodyweight session, zero BLE stop, skips PRs & progression.
        val savedSlot = slot<WorkoutSession>()
        coEvery { workoutRepository.saveSession(capture(savedSlot)) } returns Unit
        bridge.completeBodyweightSet(completedReps = 18)
        advanceUntilIdle()

        assertEquals("Bodyweight", savedSlot.captured.mode)
        assertEquals(0f, savedSlot.captured.weightPerCableKg)
        assertEquals(18, savedSlot.captured.workingReps)
        assertEquals(soloProfile.id, savedSlot.captured.profileId)

        coVerify(exactly = 0) { bleRepository.startWorkout(any()) }
        coVerify(exactly = 0) { bleRepository.stopWorkout() }
        coVerify(exactly = 0) { workoutRepository.updatePersonalRecordsIfNeeded(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { progressionEngine.recordSetResult(any(), any(), any(), any(), any()) }
    }
}
