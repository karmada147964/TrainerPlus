package nl.nielsnotsmurf.cleanui.ui

import nl.nielsnotsmurf.cleanui.sound.CleanSounds
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nl.nielsnotsmurf.cleanui.logic.CustomExercise
import nl.nielsnotsmurf.cleanui.logic.CustomExercises
import nl.nielsnotsmurf.cleanui.logic.PinLock
import nl.nielsnotsmurf.cleanui.data.CleanUiStore
import nl.nielsnotsmurf.cleanui.gateway.TrainerGateway
import nl.nielsnotsmurf.cleanui.logic.LoadCalculator
import nl.nielsnotsmurf.cleanui.logic.OneRepMaxTest
import nl.nielsnotsmurf.cleanui.logic.PendingWeightDecision
import nl.nielsnotsmurf.cleanui.logic.WorkoutBuilder
import nl.nielsnotsmurf.cleanui.logic.WorkoutSchedule
import nl.nielsnotsmurf.cleanui.logic.Progression
import nl.nielsnotsmurf.cleanui.logic.ExerciseSettings
import nl.nielsnotsmurf.cleanui.logic.Routine
import nl.nielsnotsmurf.cleanui.logic.RoutineItem
import nl.nielsnotsmurf.cleanui.logic.Routines
import nl.nielsnotsmurf.cleanui.logic.SupersetConfig
import nl.nielsnotsmurf.cleanui.logic.WeightAdjustment
import nl.nielsnotsmurf.cleanui.logic.WeightAdjustmentChoice
import nl.nielsnotsmurf.cleanui.model.LivePhase
import nl.nielsnotsmurf.cleanui.model.LiveWorkout
import nl.nielsnotsmurf.cleanui.platform.formatDate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nl.nielsnotsmurf.cleanui.model.Attempt
import nl.nielsnotsmurf.cleanui.model.AttemptOutcome
import nl.nielsnotsmurf.cleanui.model.EchoLevelChoice
import nl.nielsnotsmurf.cleanui.model.CleanSettings
import nl.nielsnotsmurf.cleanui.model.ExerciseGuide
import nl.nielsnotsmurf.cleanui.model.HistoryEntry
import nl.nielsnotsmurf.cleanui.model.SetSpec
import nl.nielsnotsmurf.cleanui.model.SetKind
import nl.nielsnotsmurf.cleanui.model.OneRepMaxSource
import nl.nielsnotsmurf.cleanui.model.ExerciseCard
import nl.nielsnotsmurf.cleanui.model.Lifter
import nl.nielsnotsmurf.cleanui.model.LifterLoad
import nl.nielsnotsmurf.cleanui.model.OneRepMax
import nl.nielsnotsmurf.cleanui.model.SetPlan
import nl.nielsnotsmurf.cleanui.model.TrainerConnection
import nl.nielsnotsmurf.cleanui.model.TrainingMode
import nl.nielsnotsmurf.cleanui.model.WeightUnit

/** Sentinel exercise ID for one-off Just Lift sessions (never triggers 1RM or routine updates). */
const val JUST_LIFT_EXERCISE_ID = "just_lift"

fun isJustLiftExercise(exerciseId: String?): Boolean = exerciseId == JUST_LIFT_EXERCISE_ID

val JUST_LIFT_EXERCISE = ExerciseCard(
    id = JUST_LIFT_EXERCISE_ID,
    name = "Just Lift",
    muscleGroup = "",
    equipment = listOf("Cables"),
    cableConfig = "DOUBLE"
)
import nl.nielsnotsmurf.cleanui.theme.CleanColors
import nl.nielsnotsmurf.cleanui.theme.LifterColors
import nl.nielsnotsmurf.cleanui.platform.nowMillis
import kotlin.math.abs

/** A lifter plus the colour the Clean UI draws them in. */
data class UiLifter(val lifter: Lifter, val color: Color) {
    val id: String get() = lifter.id
    val name: String get() = lifter.name
}

data class CleanUiState(
    val lifters: List<UiLifter> = emptyList(),
    val activeLifters: List<UiLifter> = emptyList(),
    val exercises: List<ExerciseCard> = emptyList(),
    val connection: TrainerConnection = TrainerConnection.Disconnected,
    val unit: WeightUnit = WeightUnit.KG,
    /** lifterId -> exerciseId -> resolved 1RM (stored, history or related). */
    val oneRepMaxes: Map<String, Map<String, OneRepMax>> = emptyMap(),
    val customExercises: List<CustomExercise> = emptyList()
) {
    fun oneRepMax(lifterId: String, exerciseId: String): OneRepMax? = oneRepMaxes[lifterId]?.get(exerciseId)

    val recentExercises: List<ExerciseCard>
        get() = exercises.filter { it.lastPerformedAt != null }
            .sortedByDescending { it.lastPerformedAt }
            .take(5)
}

data class SetupState(
    val exercise: ExerciseCard,
    val mode: TrainingMode = TrainingMode.OLD_SCHOOL,
    val percent: Int = 75,
    val sets: List<SetSpec> = List(3) { SetSpec() },
    /** Timed sets: seconds per set, or null for rep-based sets. */
    val durationSeconds: Int? = null,
    /** "SINGLE" or "DOUBLE". */
    val cableConfig: String = if (exercise.cableConfig == "SINGLE") "SINGLE" else "DOUBLE",
    val eccentricLoadPercent: Int = 100,
    val echoLevel: EchoLevelChoice = EchoLevelChoice.HARDER,
    val progressionKg: Float = 0f,
    /** Loads a lifter set by hand; they win over the %-of-1RM value. */
    val overridesKg: Map<String, Float> = emptyMap(),
    /** Last load used per lifter, for lifters without a 1RM. */
    val lastUsedKg: Map<String, Float> = emptyMap(),
    /** Demo video and description, when the exercise has one. */
    val guide: ExerciseGuide? = null,
    val isStarting: Boolean = false,
    val error: String? = null
) {
    /** The % of 1RM a set uses: its own, or the exercise's. */
    fun percentFor(setIndex: Int): Int = sets.getOrNull(setIndex)?.percent ?: percent
}

/** One exercise slot in an open built workout or routine. */
data class BuiltItem(
    val itemId: String,
    val exercise: ExerciseCard,
    val settings: ExerciseSettings = ExerciseSettings(),
    val supersetGroupId: String? = null,
    /** True when an imported routine references a deleted custom exercise. */
    val isMissing: Boolean = false
)

/** A workout built from muscle groups or opened from a saved routine, with slot-level identity. */
data class BuiltWorkout(
    val groups: List<String>,
    val minutes: Int,
    val items: List<BuiltItem>,
    val percent: Int = 60,
    val sets: Int = 3,
    val reps: Int = 10,
    /** "lifterId::itemId" -> load set by hand on the plan screen. */
    val overridesKg: Map<String, Float> = emptyMap(),
    /** "lifterId::exerciseId" -> load used last time, for exercises without a 1RM. */
    val lastUsedKg: Map<String, Float> = emptyMap(),
    val isStarting: Boolean = false,
    val error: String? = null,
    /** Set when the workout is a saved routine: changes are saved into it. */
    val routineId: String? = null,
    val name: String? = null,
    /** Moves swapped out (by [WorkoutBuilder.sameKey]), so swap doesn't bring them back. */
    val swappedOut: Set<String> = emptySet(),
    /** The base training mode; each slot can override in [BuiltItem.settings]. */
    val mode: TrainingMode = TrainingMode.OLD_SCHOOL,
    /** AMRAP on top of the mode: every set goes to failure. */
    val amrap: Boolean = false,
    /** Superset rest configurations keyed by group id. */
    val supersets: Map<String, SupersetConfig> = emptyMap()
) {
    val exercises: List<ExerciseCard> get() = items.map { it.exercise }
    val title: String get() = name ?: groups.joinToString(" & ")

    fun modeFor(item: BuiltItem): TrainingMode = Routines.modeFor(mode, item.settings)
    fun setsFor(item: BuiltItem): Int = Routines.setsFor(sets, item.settings)
    fun repsFor(item: BuiltItem): Int = Routines.repsFor(reps, item.settings)
    fun amrapFor(item: BuiltItem): Boolean = Routines.amrapFor(amrap, item.settings)
    fun durationFor(item: BuiltItem): Int? = Routines.durationFor(item.settings)
    val totalSets: Int get() = items.sumOf { setsFor(it) }
}

enum class TestPhase { INTRO, ATTEMPT, RESULT }

/** The 1RM test in progress: one lifter working through [exerciseIds]. */
data class TestState(
    val lifterId: String,
    val exerciseIds: List<String>,
    val index: Int,
    val phase: TestPhase,
    val kg: Float,
    val startReason: OneRepMaxTest.StartReason,
    val attempts: List<Attempt> = emptyList(),
    /** When the rest before the next attempt ends (epoch ms); 0 means no rest running. */
    val restEndsAt: Long = 0L,
    /** When the current attempt was sent to the trainer; 0 when none is waiting to be recorded. */
    val liftStartedAt: Long = 0L,
    val guide: ExerciseGuide? = null,
    val isStarting: Boolean = false,
    val error: String? = null
) {
    val exerciseId: String get() = exerciseIds[index]
    val isLast: Boolean get() = index >= exerciseIds.lastIndex
    val best: Float? get() = OneRepMaxTest.best(attempts)
}

class CleanViewModel(
    private val gateway: TrainerGateway,
    private val store: CleanUiStore
) : ViewModel() {

    private val relatedCache = MutableStateFlow<Map<String, Float?>>(emptyMap())
    private var idNonce = 0

    private val uiLifters = combine(gateway.lifters, gateway.activeLifterIds) { all, activeIds ->
        val decorated = all.mapIndexed { i, l -> UiLifter(l, LifterColors.forLifter(l.colorArgb, i)) }
        val byId = decorated.associateBy { it.id }
        decorated to activeIds.mapNotNull { byId[it] }
    }

    /** Merged library: built-in exercises from gateway + user custom exercises from CleanUiStore. */
    private val allExercises = combine(
        gateway.exercises,
        store.customExercises,
        gateway.history
    ) { builtIn, custom, hist ->
        val lastByEx = hist.groupBy { it.exerciseId }.mapValues { (_, list) -> list.maxOf { it.timestamp } }
        val customCards = custom.map { it.toCard(lastPerformedAt = lastByEx[it.id]) }
        val builtInIds = builtIn.map { it.id }.toSet()
        customCards.filter { it.id !in builtInIds } + builtIn
    }

    private val resolvedOneRepMaxes = combine(
        gateway.lifters,
        store.storedOneRepMaxes,
        relatedCache,
        allExercises,
        store.exerciseOneRepMaxes
    ) { lifters, stored, related, exercises, ownByLifter ->
        lifters.associate { lifter ->
            val storedForLifter = stored[lifter.id].orEmpty()
            val exerciseIds = storedForLifter.keys +
                related.keys.filter { it.startsWith(lifter.id + KEY_SEP) }.map { it.substringAfter(KEY_SEP) }
            val resolved = exerciseIds.mapNotNull { exId ->
                LoadCalculator.resolveOneRepMax(
                    stored = storedForLifter[exId],
                    history = emptyList(),
                    relatedKg = related[relatedKey(lifter.id, exId)]
                )?.let { exId to it }
            }.toMap()
            val real = resolved.filterValues { !it.isEstimate }
            val mapped = exercises.mapNotNull { ex ->
                if (ex.id in real || ex.isBodyweight) return@mapNotNull null
                store.oneRepMaxMap.estimate(ex.id, real)?.let { ex.id to OneRepMax(it, OneRepMaxSource.RELATED) }
            }
            val own = ownByLifter[lifter.id].orEmpty().mapValues { (_, kg) -> OneRepMax(kg, OneRepMaxSource.MANUAL) }
            lifter.id to resolved + mapped + own
        }
    }.flowOn(Dispatchers.Default)

    val state: StateFlow<CleanUiState> = combine(
        uiLifters,
        allExercises,
        gateway.connection,
        gateway.weightUnit,
        combine(resolvedOneRepMaxes, store.customExercises) { orms, custom -> orms to custom }
    ) { (all, active), exercises, connection, unit, (orms, custom) ->
        CleanUiState(all, active, exercises, connection, unit, orms, custom)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CleanUiState())

    /** Finished workouts for the History tab, newest first. */
    val history: StateFlow<List<HistoryEntry>> =
        gateway.history.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun deleteWorkouts(ids: List<String>) = gateway.deleteWorkouts(ids)

    val settings: StateFlow<CleanSettings> =
        gateway.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CleanSettings())

    fun updateSettings(transform: (CleanSettings) -> CleanSettings) = gateway.updateSettings(transform)

    /** Live heart rate of whoever lifts next, or null without a broadcasting sensor. */
    val heartRate: StateFlow<Int?> =
        gateway.liveHeartRate.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The LED scheme picked last, or -1 when none was picked yet. */
    val ledScheme: StateFlow<Int> = store.ledScheme
        .map { i -> i?.takeIf { it in gateway.ledSchemes.indices } ?: -1 }
        .stateIn(viewModelScope, SharingStarted.Eagerly, -1)

    /** Menu and button sounds (Settings). */
    val uiSounds: StateFlow<Boolean> = store.uiSounds.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setUiSounds(on: Boolean) {
        viewModelScope.launch { store.setUiSounds(on) }
    }

    init {
        viewModelScope.launch { uiSounds.collect { CleanSounds.uiEnabled = it } }
        viewModelScope.launch { gateway.settings.collect { CleanSounds.workoutEnabled = it.beeps } }
        // The app's accent follows the LED colour.
        viewModelScope.launch {
            ledScheme.collect { i ->
                val argb = gateway.ledSchemes.getOrNull(i)?.colorsArgb?.firstOrNull()
                CleanColors.setAccent(argb?.let { Color(it) } ?: CleanColors.DefaultAccent)
            }
        }
    }

    fun setLedScheme(index: Int) {
        gateway.setLedScheme(index)
        viewModelScope.launch { store.setLedScheme(index) }
    }

    /** Hides demo videos when "Show exercise videos" is off, as the classic screens do. */
    private fun ExerciseGuide.respectVideoSetting(): ExerciseGuide =
        if (settings.value.videos) this else copy(videoUrl = null, thumbnailUrl = null)

    /** Returns an [ExerciseGuide] for built-in or custom exercises without failing on custom IDs. */
    suspend fun guideFor(exercise: ExerciseCard): ExerciseGuide? {
        if (exercise.isCustom) {
            return ExerciseGuide(
                description = exercise.description,
                region = exercise.region,
                muscles = exercise.muscles,
                name = exercise.name
            ).respectVideoSetting()
        }
        return runCatching { gateway.exerciseGuide(exercise.id) }.getOrNull()?.respectVideoSetting()
    }

    private val defaultReps: Int get() = gateway.defaultReps.coerceIn(1, 50)
    private val defaultSets: Int get() = settings.value.defaultSets.coerceIn(1, 10)
    private val defaultKind: SetKind get() = if (settings.value.defaultAmrap) SetKind.AMRAP else SetKind.REPS
    private val defaultPercent: Int get() = settings.value.defaultPercent.coerceIn(30, 100)
    private val defaultRest: Int get() = settings.value.defaultRestSeconds.coerceIn(0, 600)

    private fun defaultSetList(rest: Int = defaultRest) = List(defaultSets) { SetSpec(kind = defaultKind, reps = defaultReps, restSeconds = rest) }

    // ---- Custom Exercises CRUD ----

    private val customLock = Mutex()

    fun routinesUsingExercise(exerciseId: String): List<Routine> =
        routines.value.filter { r -> r.resolvedItems().any { it.exerciseId == exerciseId } }

    fun addCustomExercise(
        name: String,
        isBodyweight: Boolean,
        region: String,
        muscleGroup: String,
        equipment: List<String>,
        cableConfig: String,
        onCreated: ((ExerciseCard) -> Unit)? = null
    ): String? {
        val err = CustomExercises.validate(name, region)
        if (err != null) return err
        val now = nowMillis()
        val existingIds = state.value.customExercises.map { it.id }.toSet()
        var id = CustomExercises.generateId(now, idNonce++)
        while (id in existingIds) id = CustomExercises.generateId(now, idNonce++)
        val clean = CustomExercise(
            id = id,
            name = name.trim().take(CustomExercises.MAX_NAME_LENGTH),
            isBodyweight = isBodyweight,
            region = region.ifBlank { CustomExercises.ALLOWED_REGIONS.first() },
            muscleGroup = muscleGroup.trim(),
            equipment = if (isBodyweight) emptyList() else equipment,
            cableConfig = if (isBodyweight) "DOUBLE" else cableConfig,
            isFavorite = false,
            createdAt = now,
            updatedAt = now
        )
        viewModelScope.launch {
            customLock.withLock {
                val cur = store.customExercises.first()
                store.saveCustomExercises(listOf(clean) + cur)
            }
            onCreated?.invoke(clean.toCard())
        }
        return null
    }

    fun updateCustomExercise(updated: CustomExercise): String? {
        val err = CustomExercises.validate(updated.name, updated.region)
        if (err != null) return err
        val now = nowMillis()
        val sanitized = updated.copy(
            name = updated.name.trim().take(CustomExercises.MAX_NAME_LENGTH),
            muscleGroup = updated.muscleGroup.trim(),
            equipment = if (updated.isBodyweight) emptyList() else updated.equipment,
            cableConfig = if (updated.isBodyweight) "DOUBLE" else updated.cableConfig,
            updatedAt = now
        )
        viewModelScope.launch {
            var flippedToBodyweight = false
            customLock.withLock {
                val cur = store.customExercises.first()
                val old = cur.firstOrNull { it.id == sanitized.id }
                flippedToBodyweight = old != null && !old.isBodyweight && sanitized.isBodyweight
                val next = cur.map { if (it.id == sanitized.id) sanitized else it }
                store.saveCustomExercises(next)
            }
            if (flippedToBodyweight) {
                // Clear stale 1RMs and cable overrides/modes when converting Cable -> Bodyweight.
                store.clearExerciseKeys(sanitized.id)
                updateRoutines { list ->
                    list.map { r ->
                        val items = r.resolvedItems()
                        if (items.none { it.exerciseId == sanitized.id }) return@map r
                        val cleanedItems = items.map { item ->
                            if (item.exerciseId != sanitized.id) item
                            else item.copy(
                                fallbackName = sanitized.name,
                                settings = item.settings.copy(mode = null, echoLevel = null, eccentricPercent = null)
                            )
                        }
                        val slotIds = items.filter { it.exerciseId == sanitized.id }.map { it.itemId }.toSet()
                        val cleanedOverrides = r.overridesKg.filterKeys { k -> k.substringAfter("::", "") !in slotIds }
                        r.copy(overridesKg = cleanedOverrides).withItems(cleanedItems, r.supersets)
                    }
                }
            }
            // Refresh open BuiltWorkout cards if this exercise is currently displayed there.
            val newCard = sanitized.toCard()
            _workout.update { w ->
                w?.copy(
                    items = w.items.map { item ->
                        if (item.exercise.id == sanitized.id) item.copy(exercise = newCard, isMissing = false) else item
                    }
                )
            }
        }
        return null
    }

    fun deleteCustomExercise(exerciseId: String) {
        viewModelScope.launch {
            customLock.withLock {
                val cur = store.customExercises.first()
                store.saveCustomExercises(cur.filterNot { it.id == exerciseId })
            }
            // Prune deleted custom exercise from routines (dissolving <2 supersets) and clean 1RM keys.
            updateRoutines { list -> list.map { r -> Routines.pruneExercise(r, exerciseId) } }
            store.clearExerciseKeys(exerciseId)
            _workout.update { w ->
                if (w == null) null
                else {
                    val remaining = w.items.filterNot { it.exercise.id == exerciseId }
                    val (normItems, normSupersets) = normalizeBuilt(remaining, w.supersets)
                    w.copy(items = normItems, supersets = normSupersets)
                }
            }
        }
    }

    // ---- Setup ----

    private val _setup = MutableStateFlow<SetupState?>(null)
    val setup: StateFlow<SetupState?> = _setup.asStateFlow()

    fun addLifter(name: String, colorArgb: Int) {
        if (name.isNotBlank()) gateway.addLifter(name.trim(), colorArgb)
    }

    fun deleteLifter(lifterId: String) {
        if (state.value.lifters.size <= 1) return
        gateway.deleteLifter(lifterId)
        if (session.value.signedIn == lifterId) signOut()
        viewModelScope.launch {
            store.setPinHash(lifterId, null)
            store.setTourStatus(lifterId, null)
        }
    }

    fun toggleLifter(lifterId: String) {
        val current = state.value.activeLifters.map { it.id }
        val next = if (lifterId in current) current - lifterId else current + lifterId
        if (next.isNotEmpty() && next.size <= MAX_LIFTERS) gateway.setActiveLifters(next)
    }

    /**
     * Looks up related-exercise estimates for lifters with no 1RM for [exercise].
     * Called as rows scroll into view; each pair is only asked once.
     */
    fun requestEstimates(exercise: ExerciseCard) {
        if (exercise.isBodyweight || exercise.isCustom || isJustLiftExercise(exercise.id)) return
        val s = state.value
        s.activeLifters.forEach { l ->
            val key = relatedKey(l.id, exercise.id)
            if (s.oneRepMax(l.id, exercise.id) != null || relatedCache.value.containsKey(key)) return@forEach
            relatedCache.update { it + (key to null) }
            viewModelScope.launch {
                val kg = runCatching { gateway.relatedOneRepMaxKg(l.id, exercise) }.getOrNull()
                if (kg != null) relatedCache.update { it + (key to kg) }
            }
        }
    }

    /** Opens a one-off Just Lift session (weight, reps, sets, rest, mode directly — no exercise, 1RM, or routine). */
    fun openJustLift() {
        _setup.value = SetupState(
            exercise = JUST_LIFT_EXERCISE,
            sets = defaultSetList(),
            percent = 0,
            durationSeconds = null
        )
        viewModelScope.launch {
            val lifter = state.value.activeLifters.firstOrNull()?.id ?: return@launch
            val last = runCatching { gateway.lastPlan(lifter, JUST_LIFT_EXERCISE) }.getOrNull() ?: return@launch
            _setup.update {
                if (it == null || !isJustLiftExercise(it.exercise.id)) it
                else it.copy(
                    mode = last.mode,
                    durationSeconds = last.durationSeconds,
                    cableConfig = last.cableConfig,
                    eccentricLoadPercent = last.eccentricLoadPercent,
                    echoLevel = last.echoLevel,
                    progressionKg = last.progressionKg
                )
            }
        }
        viewModelScope.launch {
            val last = state.value.activeLifters.mapNotNull { l ->
                runCatching { gateway.lastUsedLoadKg(l.id, JUST_LIFT_EXERCISE) }.getOrNull()?.let { l.id to it }
            }.toMap()
            _setup.update {
                if (it == null || !isJustLiftExercise(it.exercise.id)) it
                else it.copy(lastUsedKg = last)
            }
        }
    }

    fun openSetup(exercise: ExerciseCard) {
        requestEstimates(exercise)
        // Bodyweight exercises default to rep-based (durationSeconds = null) so lifters can freely
        // toggle between Count reps and Timed on SetSetupScreen.
        _setup.value = SetupState(
            exercise = exercise,
            sets = defaultSetList(),
            percent = defaultPercent,
            durationSeconds = null
        )
        viewModelScope.launch {
            val lifter = state.value.activeLifters.firstOrNull()?.id ?: return@launch
            val last = runCatching { gateway.lastPlan(lifter, exercise) }.getOrNull() ?: return@launch
            _setup.update {
                it?.copy(
                    mode = if (exercise.isBodyweight) TrainingMode.OLD_SCHOOL else last.mode,
                    durationSeconds = last.durationSeconds,
                    cableConfig = last.cableConfig,
                    eccentricLoadPercent = last.eccentricLoadPercent,
                    echoLevel = last.echoLevel,
                    progressionKg = if (exercise.isBodyweight) 0f else last.progressionKg
                )
            }
        }
        viewModelScope.launch {
            val guide = guideFor(exercise) ?: return@launch
            _setup.update { if (it?.exercise?.id == exercise.id) it.copy(guide = guide) else it }
        }
        if (!exercise.isBodyweight) {
            viewModelScope.launch {
                val last = state.value.activeLifters.mapNotNull { l ->
                    gateway.lastUsedLoadKg(l.id, exercise)?.let { l.id to it }
                }.toMap()
                _setup.update { it?.copy(lastUsedKg = last) }
            }
        }
    }

    fun updateSetup(transform: (SetupState) -> SetupState) {
        _setup.update { it?.let(transform)?.copy(error = null) }
    }

    fun setPercent(percent: Int) = updateSetup {
        val keep = it.overridesKg.filterKeys { id -> state.value.oneRepMax(id, it.exercise.id) == null }
        it.copy(percent = percent.coerceIn(30, 100), overridesKg = keep)
    }

    fun loadFor(lifterId: String, setup: SetupState): Float = loadFor(lifterId, setup, 0)

    fun loadFor(lifterId: String, setup: SetupState, setIndex: Int): Float {
        if (setup.exercise.isBodyweight) return 0f
        if (isJustLiftExercise(setup.exercise.id)) {
            return (setup.overridesKg[lifterId] ?: setup.lastUsedKg[lifterId] ?: DEFAULT_LOAD_KG)
                .coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG)
        }
        val pct = setup.percentFor(setIndex)
        val orm = state.value.oneRepMax(lifterId, setup.exercise.id)
        val base = setup.overridesKg[lifterId]
            ?: if (orm != null) return LoadCalculator.loadForPercent(orm.kg, pct)
            else setup.lastUsedKg[lifterId] ?: DEFAULT_LOAD_KG
        if (pct == setup.percent) return base
        return LoadCalculator.roundToStep(base * pct / setup.percent).coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG)
    }

    fun toggleFavorite(exercise: ExerciseCard) {
        viewModelScope.launch {
            if (exercise.isCustom) {
                customLock.withLock {
                    val cur = store.customExercises.first()
                    store.saveCustomExercises(cur.map { if (it.id == exercise.id) it.copy(isFavorite = !it.isFavorite) else it })
                }
            } else {
                runCatching { gateway.toggleFavorite(exercise.id) }
            }
        }
    }

    fun nudgeLoad(lifterId: String, deltaKg: Float) = updateSetup {
        if (it.exercise.isBodyweight) return@updateSetup it
        val now = loadFor(lifterId, it)
        val next = LoadCalculator.roundToStep(now + deltaKg).coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG)
        it.copy(overridesKg = it.overridesKg + (lifterId to next))
    }

    fun start(onStarted: () -> Unit) {
        val s = _setup.value ?: return
        val lifters = state.value.activeLifters
        if (lifters.isEmpty()) {
            updateSetup { it.copy(error = "Choose who's training first.") }
            return
        }
        val isJustLift = isJustLiftExercise(s.exercise.id)
        val plan = SetPlan(
            exercise = s.exercise,
            mode = if (s.exercise.isBodyweight) TrainingMode.OLD_SCHOOL else s.mode,
            percentOfOneRepMax = if (s.exercise.isBodyweight || isJustLift) 0 else s.percent,
            sets = s.sets,
            loads = lifters.map { l -> LifterLoad(l.id, s.sets.indices.map { i -> loadFor(l.id, s, i) }) },
            cableConfig = if (s.exercise.isBodyweight) "DOUBLE" else s.cableConfig,
            durationSeconds = s.durationSeconds,
            eccentricLoadPercent = s.eccentricLoadPercent,
            echoLevel = s.echoLevel,
            progressionKg = if (s.exercise.isBodyweight) 0f else s.progressionKg,
            planId = s.exercise.id
        )
        val schedule = WorkoutSchedule.build(listOf(plan))
        _setup.update { it?.copy(isStarting = true) }
        if (!s.exercise.isBodyweight && !isJustLift) {
            viewModelScope.launch { store.setLastPercent(s.exercise.id, s.percent) }
        }
        gateway.startScheduledWorkout(
            name = s.exercise.name,
            schedule = schedule,
            onStarted = {
                _setup.update { it?.copy(isStarting = false) }
                startedLive(listOf(plan), routine = null)
                onStarted()
            },
            onFailed = { msg -> _setup.update { it?.copy(isStarting = false, error = msg) } }
        )
    }

    // ---- Muscle-group workout & Routine editor ----

    private val _workout = MutableStateFlow<BuiltWorkout?>(null)
    val workout: StateFlow<BuiltWorkout?> = _workout.asStateFlow()

    private fun nextItemId(exerciseId: String, existing: Set<String>): String {
        val clean = exerciseId.replace("::", "_").replace("|", "_")
        val base = "s_${nowMillis().toString(36)}_${(idNonce++).toString(36)}_${clean.take(8)}"
        var id = base
        var n = 2
        while (id in existing) id = "${base}_${n++}"
        return id
    }

    private fun normalizeBuilt(
        items: List<BuiltItem>,
        supersets: Map<String, SupersetConfig>
    ): Pair<List<BuiltItem>, Map<String, SupersetConfig>> {
        val byItemId = items.associateBy { it.itemId }
        val (normRoutineItems, normSupersets) = Routines.normalize(
            items.map { RoutineItem(it.itemId, it.exercise.id, it.exercise.name, it.settings, it.supersetGroupId) },
            supersets
        )
        val rebuilt = normRoutineItems.mapNotNull { ri ->
            byItemId[ri.itemId]?.copy(settings = ri.settings, supersetGroupId = ri.supersetGroupId)
        }
        return rebuilt to normSupersets
    }

    private fun builderScore(ex: ExerciseCard): Float {
        val s = state.value
        val orms = s.activeLifters.mapNotNull { s.oneRepMax(it.id, ex.id) }
        return orms.count { !it.isEstimate } * 10f + orms.count { it.isEstimate } * 3f +
            (if (ex.isFavorite) 4f else 0f) + (if (ex.lastPerformedAt != null) 1f else 0f) + ex.popularity
    }

    fun buildWorkout(groups: List<String>, minutes: Int) {
        val s = state.value
        val count = WorkoutBuilder.exerciseCount(minutes, s.activeLifters.size, groups.size, defaultSets)
        val exercises = WorkoutBuilder.build(s.exercises, groups, count, ::builderScore)
        val used = mutableSetOf<String>()
        val items = exercises.map { ex ->
            val id = nextItemId(ex.id, used).also { used += it }
            BuiltItem(itemId = id, exercise = ex)
        }
        _workout.value = BuiltWorkout(
            groups = groups,
            minutes = minutes,
            items = items,
            percent = defaultPercent,
            sets = defaultSets,
            reps = defaultReps,
            amrap = settings.value.defaultAmrap
        )
        exercises.forEach(::prepareWorkoutExercise)
    }

    /**
     * Changes the workout on the plan screen. A workout opened from a routine saves every
     * change straight into the routine, so there is no separate save step to forget.
     */
    private fun editWorkout(transform: (BuiltWorkout) -> BuiltWorkout) {
        val w = _workout.value ?: return
        val raw = transform(w).copy(error = null)
        val (normItems, normSupersets) = normalizeBuilt(raw.items, raw.supersets)
        val validSlots = normItems.map { it.itemId }.toSet()
        val next = raw.copy(
            items = normItems,
            supersets = normSupersets,
            overridesKg = raw.overridesKg.filterKeys { k -> k.substringAfter("::", "") in validSlots }
        )
        _workout.value = next
        next.routineId?.let { id ->
            val routineItems = next.items.map {
                RoutineItem(
                    itemId = it.itemId,
                    exerciseId = it.exercise.id,
                    fallbackName = it.exercise.name,
                    settings = it.settings,
                    supersetGroupId = it.supersetGroupId
                )
            }
            updateRoutine(id) {
                it.copy(
                    name = next.name ?: it.name,
                    percent = next.percent,
                    sets = next.sets,
                    reps = next.reps,
                    overridesKg = next.overridesKg,
                    raisedFrom = it.raisedFrom.takeIf { _ -> next.percent == it.percent },
                    mode = next.mode,
                    amrap = next.amrap
                ).withItems(routineItems, next.supersets)
            }
        }
    }

    /** Swaps the slot [itemId] for another exercise in the same region. */
    fun substituteInWorkout(itemId: String) {
        val w = _workout.value ?: return
        val target = w.items.firstOrNull { it.itemId == itemId } ?: return
        val sub = WorkoutBuilder.substitute(target.exercise, w.exercises, state.value.exercises, ::builderScore, w.swappedOut)
        if (sub == null) {
            _workout.update { it?.copy(error = "No other ${target.exercise.region.lowercase()} exercise to swap in. Add one by hand instead.") }
            return
        }
        editWorkout {
            it.copy(
                items = it.items.map { item ->
                    if (item.itemId == itemId) item.copy(exercise = sub, isMissing = false) else item
                },
                overridesKg = it.overridesKg.filterKeys { k -> k.substringAfter("::", "") != itemId },
                swappedOut = it.swappedOut + WorkoutBuilder.sameKey(target.exercise)
            )
        }
        prepareWorkoutExercise(sub)
    }

    fun removeFromWorkout(itemId: String) =
        editWorkout { w ->
            w.copy(
                items = w.items.filterNot { it.itemId == itemId },
                overridesKg = w.overridesKg.filterKeys { k -> k.substringAfter("::", "") != itemId }
            )
        }

    /** Moves the slot [itemId] one place up (negative [delta]) or down without fracturing supersets. */
    fun moveInWorkout(itemId: String, delta: Int) = editWorkout { w ->
        val idx = w.items.indexOfFirst { it.itemId == itemId }
        val to = idx + delta
        if (idx !in w.items.indices || to !in w.items.indices) return@editWorkout w
        val currentGroup = w.items[idx].supersetGroupId
        val targetGroup = w.items[to].supersetGroupId
        val list = w.items.toMutableList()
        if (currentGroup != null && currentGroup == targetGroup) {
            // Reorder inside the same superset.
            list.add(to, list.removeAt(idx))
        } else if (currentGroup != null) {
            // Move the entire contiguous superset block past the neighboring block.
            val start = list.indexOfFirst { it.supersetGroupId == currentGroup }
            val end = list.indexOfLast { it.supersetGroupId == currentGroup }
            val block = list.subList(start, end + 1).toList()
            val rest = list.filterIndexed { i, _ -> i !in start..end }.toMutableList()
            val insertAt = if (delta < 0) (start - 1).coerceAtLeast(0) else (start + 1).coerceAtMost(rest.size)
            rest.addAll(insertAt, block)
            return@editWorkout w.copy(items = rest)
        } else if (targetGroup != null) {
            // Hop cleanly over the neighboring superset block without landing inside it.
            val start = list.indexOfFirst { it.supersetGroupId == targetGroup }
            val end = list.indexOfLast { it.supersetGroupId == targetGroup }
            val moved = list.removeAt(idx)
            val dest = if (delta < 0) start else end // after removeAt(idx), end shifts to end-1, +1 = end
            list.add(dest.coerceIn(0, list.size), moved)
        } else {
            list.add(to, list.removeAt(idx))
        }
        w.copy(items = list)
    }

    /** Links two slots into a contiguous superset group (joining an existing group if present). */
    fun linkSuperset(itemIdA: String, itemIdB: String) = editWorkout { w ->
        val idxA = w.items.indexOfFirst { it.itemId == itemIdA }
        val idxB = w.items.indexOfFirst { it.itemId == itemIdB }
        if (idxA < 0 || idxB < 0 || idxA == idxB) return@editWorkout w
        val a = w.items[idxA]
        val b = w.items[idxB]
        val groupId = a.supersetGroupId ?: b.supersetGroupId ?: "ss_${nowMillis().toString(36)}_${(idNonce++).toString(36)}"
        val list = w.items.toMutableList()
        // If merging two existing groups, fold b's group into a's group; otherwise make b adjacent to a.
        val groupB = b.supersetGroupId
        val updated = if (groupB != null && groupB != groupId) {
            val moving = list.filter { it.supersetGroupId == groupB }.map { it.copy(supersetGroupId = groupId) }
            val remaining = list.filterNot { it.supersetGroupId == groupB }.toMutableList()
            val insertAfter = remaining.indexOfLast { it.supersetGroupId == groupId || it.itemId == itemIdA }
            remaining.addAll(insertAfter + 1, moving)
            remaining
        } else {
            val itemB = list.removeAt(idxB).copy(supersetGroupId = groupId)
            val newIdxA = list.indexOfFirst { it.itemId == itemIdA }
            list[newIdxA] = list[newIdxA].copy(supersetGroupId = groupId)
            val insertAfter = list.indexOfLast { it.supersetGroupId == groupId }
            list.add(insertAfter + 1, itemB)
            list
        }
        val nextSupersets = if (groupId in w.supersets) w.supersets else w.supersets + (groupId to SupersetConfig(id = groupId))
        w.copy(items = updated, supersets = nextSupersets)
    }

    /** Removes [itemId] from its superset group (auto-dissolving groups reduced to < 2 items). */
    fun unlinkFromSuperset(itemId: String) = editWorkout { w ->
        val idx = w.items.indexOfFirst { it.itemId == itemId }
        if (idx < 0) return@editWorkout w
        val g = w.items[idx].supersetGroupId ?: return@editWorkout w
        val list = w.items.toMutableList()
        val unlinked = list.removeAt(idx).copy(supersetGroupId = null)
        val lastOfGroup = list.indexOfLast { it.supersetGroupId == g }
        // Place immediately after the remaining superset block so remaining members stay contiguous.
        val insertAt = if (lastOfGroup >= 0) lastOfGroup + 1 else idx.coerceAtMost(list.size)
        list.add(insertAt, unlinked)
        w.copy(items = list)
    }

    fun ungroupSuperset(groupId: String) = editWorkout { w ->
        w.copy(
            items = w.items.map { if (it.supersetGroupId == groupId) it.copy(supersetGroupId = null) else it },
            supersets = w.supersets - groupId
        )
    }

    fun updateSupersetConfig(groupId: String, transitionRestSeconds: Int, roundRestSeconds: Int?) = editWorkout { w ->
        val cur = w.supersets[groupId] ?: SupersetConfig(groupId)
        val next = cur.copy(
            transitionRestSeconds = transitionRestSeconds.coerceIn(
                SupersetConfig.MIN_TRANSITION_REST,
                SupersetConfig.MAX_TRANSITION_REST
            ),
            roundRestSeconds = roundRestSeconds?.coerceIn(0, 600)
        )
        w.copy(supersets = w.supersets + (groupId to next))
    }

    /** Puts standalone items and atomic superset blocks on the same equipment back to back. */
    fun groupWorkoutByEquipment() = editWorkout { w ->
        val byItemId = w.items.associateBy { it.itemId }
        val byExId = w.items.associate { it.exercise.id to it.exercise }
        val ordered = WorkoutBuilder.orderBlocksByEquipment(
            w.items.map { RoutineItem(it.itemId, it.exercise.id, it.exercise.name, it.settings, it.supersetGroupId) },
            byExId
        ).mapNotNull { byItemId[it.itemId] }
        w.copy(items = ordered)
    }

    fun setWorkoutMode(mode: TrainingMode) = editWorkout { it.copy(mode = mode) }

    fun setWorkoutAmrap(on: Boolean) = editWorkout { it.copy(amrap = on) }

    /** One slot's own mode, sets, reps, Echo, AMRAP, or timed duration; values equal to workout base are cleared. */
    fun setExerciseSettings(itemId: String, settings: ExerciseSettings) = editWorkout { w ->
        val target = w.items.firstOrNull { it.itemId == itemId } ?: return@editWorkout w
        val clean = ExerciseSettings(
            mode = if (target.exercise.isBodyweight) null else settings.mode?.takeIf { it != w.mode },
            sets = settings.sets?.coerceIn(1, 10)?.takeIf { it != w.sets },
            reps = settings.reps?.coerceIn(1, 50)?.takeIf { it != w.reps },
            echoLevel = if (target.exercise.isBodyweight) null else settings.echoLevel?.takeIf { it != EchoLevelChoice.HARDER },
            eccentricPercent = if (target.exercise.isBodyweight) null else settings.eccentricPercent?.coerceIn(0, 150)?.takeIf { it != 100 },
            amrap = settings.amrap?.takeIf { it != w.amrap },
            durationSeconds = settings.durationSeconds?.coerceIn(5, 600)
        )
        w.copy(items = w.items.map { if (it.itemId == itemId) it.copy(settings = clean) else it })
    }

    /**
     * Adds an exercise picked from the library to the open workout.
     * Supports BOTH bodyweight exercises and adding the same exercise multiple times.
     */
    fun addToWorkout(exercise: ExerciseCard) {
        val w = _workout.value ?: return
        val existingIds = w.items.map { it.itemId }.toSet()
        val newItem = BuiltItem(itemId = nextItemId(exercise.id, existingIds), exercise = exercise)
        editWorkout { cur ->
            // Append after the last non-superset item on matching equipment (or at end), never splitting a superset.
            val at = cur.items.indexOfLast {
                it.supersetGroupId == null && it.exercise.equipment.equals(exercise.equipment, ignoreCase = true)
            }
            val nextItems = if (at < 0) cur.items + newItem
            else cur.items.toMutableList().apply { add(at + 1, newItem) }
            cur.copy(items = nextItems)
        }
        prepareWorkoutExercise(exercise)
    }

    fun disconnectTrainer() = gateway.disconnectTrainer()
    fun connectTrainer() = gateway.connectTrainer()
    val canSimulate: Boolean get() = gateway.canSimulate
    fun useSimulatedTrainer() = gateway.useSimulatedTrainer()

    // ---- Routines ----

    val routines: StateFlow<List<Routine>> = store.routines
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val routineLock = Mutex()

    private fun updateRoutines(transform: (List<Routine>) -> List<Routine>) {
        viewModelScope.launch { routineLock.withLock { store.saveRoutines(transform(store.routines.first())) } }
    }

    private fun updateRoutine(id: String, transform: (Routine) -> Routine) =
        updateRoutines { list -> list.map { if (it.id == id) transform(it) else it } }

    /** Opens [routine] on the plan screen; handles missing/deleted custom exercises gracefully. */
    fun openRoutine(routine: Routine) {
        val byId = state.value.exercises.associateBy { it.id }
        val resolved = routine.resolvedItems()
        val items = resolved.map { item ->
            val card = byId[item.exerciseId]
            if (card != null) {
                BuiltItem(
                    itemId = item.itemId,
                    exercise = card,
                    settings = item.settings,
                    supersetGroupId = item.supersetGroupId
                )
            } else {
                BuiltItem(
                    itemId = item.itemId,
                    exercise = ExerciseCard(
                        id = item.exerciseId,
                        name = item.fallbackName.ifBlank { "Deleted exercise" },
                        muscleGroup = "",
                        equipment = "Bodyweight"
                    ),
                    settings = item.settings,
                    supersetGroupId = item.supersetGroupId,
                    isMissing = true
                )
            }
        }
        val migratedOverrides = buildMap {
            putAll(routine.overridesKg)
            // Ensure legacy overrides keyed by exerciseId also resolve on itemId in the editor.
            if (routine.items.isEmpty()) {
                resolved.forEach { item ->
                    routine.overridesKg.forEach { (k, v) ->
                        val sep = k.indexOf(KEY_SEP)
                        if (sep > 0 && k.substring(sep + KEY_SEP.length) == item.exerciseId) {
                            put("${k.substring(0, sep)}$KEY_SEP${item.itemId}", v)
                        }
                    }
                }
            }
        }
        _workout.value = BuiltWorkout(
            groups = items.map { it.exercise.region }.filter { it.isNotBlank() }.distinct(),
            minutes = 0,
            items = items,
            percent = routine.percent,
            sets = routine.sets,
            reps = routine.reps,
            overridesKg = migratedOverrides,
            routineId = routine.id,
            name = routine.name,
            mode = routine.mode,
            amrap = routine.amrap,
            supersets = routine.supersets
        )
        items.filterNot { it.isMissing }.map { it.exercise }.distinctBy { it.id }.forEach(::prepareWorkoutExercise)
    }

    fun newRoutine() {
        val now = nowMillis()
        val routine = Routine(
            id = "r$now",
            name = "Routine ${routines.value.size + 1}",
            exerciseIds = emptyList(),
            percent = defaultPercent,
            sets = defaultSets,
            reps = defaultReps,
            lastRaisedAt = now
        )
        updateRoutines { it + routine }
        openRoutine(routine)
    }

    fun saveWorkoutAsRoutine(name: String) {
        val w = _workout.value ?: return
        val now = nowMillis()
        val routineItems = w.items.map {
            RoutineItem(it.itemId, it.exercise.id, it.exercise.name, it.settings, it.supersetGroupId)
        }
        val routine = Routine(
            id = "r$now",
            name = name.trim().ifBlank { w.groups.joinToString(" & ").ifBlank { "Routine" } },
            exerciseIds = routineItems.map { it.exerciseId },
            percent = w.percent,
            sets = w.sets,
            reps = w.reps,
            overridesKg = w.overridesKg,
            lastRaisedAt = now,
            mode = w.mode,
            amrap = w.amrap
        ).withItems(routineItems, w.supersets)
        updateRoutines { it + routine }
        _workout.update { it?.copy(routineId = routine.id, name = routine.name, error = null) }
    }

    fun renameWorkout(name: String) {
        if (name.isBlank()) return
        editWorkout { it.copy(name = name.trim()) }
    }

    fun moveRoutine(id: String, delta: Int) {
        updateRoutines { list ->
            val from = list.indexOfFirst { it.id == id }
            val to = from + delta
            if (from < 0 || to !in list.indices) list
            else list.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    fun deleteRoutine(id: String) {
        updateRoutines { list -> list.filterNot { it.id == id } }
        _workout.update { if (it?.routineId == id) it.copy(routineId = null) else it }
    }

    fun setProgression(progression: Progression, stepPercent: Int, everyWeeks: Int) {
        val id = _workout.value?.routineId ?: return
        updateRoutine(id) {
            it.copy(
                progression = progression,
                stepPercent = stepPercent,
                everyWeeks = everyWeeks,
                lastRaisedAt = if (progression != it.progression || everyWeeks != it.everyWeeks) nowMillis() else it.lastRaisedAt
            )
        }
    }

    /** The routine being trained, keyed by slot planId (immune to duplicate exercise names). */
    private data class RoutineRun(
        val routineId: String,
        val expectedSets: Int,
        /** planId -> target reps (0 for timed sets so timed sets never block ALL_REPS). */
        val targets: Map<String, Int> = emptyMap(),
        val reps: Map<String, Int> = emptyMap()
    )

    private var routineRun: RoutineRun? = null

    init {
        viewModelScope.launch {
            gateway.liveWorkout.collect { live ->
                val run = routineRun ?: return@collect
                when (live?.phase) {
                    LivePhase.SET_DONE -> {
                        val slot = live.planId.ifBlank { live.exerciseName }
                        routineRun = run.copy(
                            reps = run.reps + ("$slot|${live.setNumber}|${resolveLiveLifterId(live)}" to live.doneReps)
                        )
                    }
                    LivePhase.FINISHED -> { routineRun = null; finishRoutine(run) }
                    else -> Unit
                }
            }
        }
    }

    // ---- Changes made during the workout + 4-Option Weight Decision ----

    /** Slot planId -> what was set by hand: reps, kg per lifter id, Echo level. */
    data class LiveEdit(
        val reps: Int? = null,
        val kgByLifter: Map<String, Float> = emptyMap(),
        val echoLevel: EchoLevelChoice? = null
    ) {
        val isEmpty: Boolean get() = reps == null && kgByLifter.isEmpty() && echoLevel == null
    }

    data class RoutineSaveOffer(val routineId: String, val routineName: String, val edits: Map<String, LiveEdit>)

    private val liveEdits = mutableMapOf<String, LiveEdit>()
    private var liveRoutine: Pair<String, String>? = null
    private var livePlans: List<SetPlan> = emptyList()
    private var wasLiveActive: Boolean = false
    private val _routineSaveOffer = MutableStateFlow<RoutineSaveOffer?>(null)
    val routineSaveOffer: StateFlow<RoutineSaveOffer?> = _routineSaveOffer.asStateFlow()

    /** Baseline planned load per (planId, lifterId) captured at start / % slider change / choice resolution. */
    private val baselinePlannedKg = mutableMapOf<Pair<String, String>, Float>()

    /** Pending unresolved manual weight decisions keyed by (planId, lifterId). */
    private val _pendingWeightDecisions = MutableStateFlow<Map<Pair<String, String>, PendingWeightDecision>>(emptyMap())

    /** Defensively resolves the active lifter id even if a host emits null for solo workouts. */
    private fun resolveLiveLifterId(live: LiveWorkout?, s: CleanUiState = state.value): String? =
        live?.lifterId?.takeIf { it.isNotBlank() }
            ?: s.activeLifters.singleOrNull()?.id
            ?: s.activeLifters.firstOrNull()?.id
            ?: s.lifters.firstOrNull()?.id

    /** Resolves the active [SetPlan] slot by planId first, falling back to exerciseId then name. */
    private fun resolveLivePlan(live: LiveWorkout?): SetPlan? = live?.let { l ->
        l.planId.takeIf { it.isNotBlank() }?.let { pid -> livePlans.firstOrNull { it.planId == pid } }
            ?: l.exerciseId.takeIf { it.isNotBlank() }?.let { eid -> livePlans.firstOrNull { it.exercise.id == eid } }
            ?: livePlans.firstOrNull { it.exercise.name == l.exerciseName }
    }

    private fun livePlanId(live: LiveWorkout?): String? = resolveLivePlan(live)?.planId

    /** Effective % of 1RM for [live] and [plan], falling back to 75% when unset. */
    private fun effectivePercentFor(live: LiveWorkout, plan: SetPlan?, livePct: Int?): Int {
        val setIdx = (live.setNumber - 1).coerceAtLeast(0)
        val setPct = plan?.sets?.getOrNull(setIdx)?.percent
        return setPct?.takeIf { it in 1..100 }
            ?: livePct?.takeIf { it in 1..100 }
            ?: plan?.percentOfOneRepMax?.takeIf { it in 1..100 }
            ?: WeightAdjustment.FALLBACK_PERCENT
    }

    private val _editsVersion = MutableStateFlow(0)
    private fun editsChanged() { _editsVersion.update { it + 1 } }

    /**
     * Adjusts the load per cable for the active/upcoming set, propagates to all remaining sets of
     * this slot across RESTING, STARTING, COUNTDOWN, and warm-up LIFTING, and records a pending
     * weight decision for the 4-option prompt.
     */
    fun adjustLiveWeight(perCableKg: Float) {
        viewModelScope.launch {
            val live = gateway.liveWorkout.first()
            val plan = resolveLivePlan(live)
            val planId = plan?.planId
            val lifter = resolveLiveLifterId(live)
            if (live?.bodyweight == true || plan?.exercise?.isBodyweight == true) return@launch
            val currentMode = live?.mode ?: plan?.mode
            if (currentMode == TrainingMode.ECHO) return@launch

            val totalSets = (live?.totalSets?.takeIf { it > 0 } ?: plan?.sets?.size ?: 0)
            val preWorking = live?.phase == LivePhase.RESTING ||
                live?.phase == LivePhase.STARTING ||
                live?.phase == LivePhase.COUNTDOWN ||
                (live?.phase == LivePhase.LIFTING && !live.warmupDone)

            if (preWorking && planId != null && lifter != null && totalSets > 0) {
                gateway.setUpcomingLoads(planId, mapOf(lifter to List(totalSets) { perCableKg }))
            }
            gateway.adjustLiveWeight(perCableKg)

            // One-off Just Lift sessions never trigger 1RM or routine updates.
            if (isJustLiftExercise(plan?.exercise?.id ?: live?.exerciseId)) return@launch

            if (plan == null || planId == null || lifter == null || live == null) return@launch

            val key = planId to lifter
            val planned = baselinePlannedKg[key]
                ?: plan.loads.firstOrNull { it.lifterId == lifter }?.weightPerCableKg
                ?: 0f
            val effPct = effectivePercentFor(live, plan, _livePercent.value)

            if (WeightAdjustment.isMeaningfullyChanged(planned, perCableKg)) {
                val e = liveEdits[planId] ?: LiveEdit()
                liveEdits[planId] = e.copy(kgByLifter = e.kgByLifter + (lifter to perCableKg))
                val decision = PendingWeightDecision(
                    planId = planId,
                    exerciseId = plan.exercise.id,
                    exerciseName = plan.exercise.name,
                    lifterId = lifter,
                    plannedKg = planned,
                    adjustedKg = perCableKg,
                    effectivePercent = effPct,
                    impliedOneRepMaxKg = WeightAdjustment.impliedOneRepMaxKg(perCableKg, effPct),
                    routineId = liveRoutine?.first,
                    routineName = liveRoutine?.second,
                    resolved = false
                )
                _pendingWeightDecisions.update { it + (key to decision) }
            } else {
                // User stepped back to planned weight: clear pending edit & decision.
                liveEdits[planId]?.let { e ->
                    val nextKg = e.kgByLifter - lifter
                    liveEdits[planId] = e.copy(kgByLifter = nextKg)
                }
                _pendingWeightDecisions.update { it - key }
            }
            editsChanged()
        }
    }

    fun adjustLiveReps(reps: Int) {
        val r = reps.coerceIn(1, 50)
        gateway.adjustNextReps(r)
        viewModelScope.launch {
            val live = gateway.liveWorkout.first()
            val plan = resolveLivePlan(live)
            if (isJustLiftExercise(plan?.exercise?.id ?: live?.exerciseId)) return@launch
            val planId = plan?.planId ?: return@launch
            liveEdits[planId] = (liveEdits[planId] ?: LiveEdit()).copy(reps = r)
            editsChanged()
        }
    }

    fun completeBodyweightSet(completedReps: Int = 0) = gateway.completeBodyweightSet(completedReps)

    fun pauseRestAutoAdvance(paused: Boolean) = gateway.pauseRestAutoAdvance(paused)

    val liveEchoLevel: StateFlow<EchoLevelChoice?> = combine(gateway.liveWorkout, _editsVersion) { live, _ ->
        val plan = resolveLivePlan(live) ?: return@combine null
        if (plan.exercise.isBodyweight) return@combine null
        if ((live?.mode ?: plan.mode) != TrainingMode.ECHO) null
        else liveEdits[plan.planId]?.echoLevel ?: echoLevels[plan.planId] ?: plan.echoLevel
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun adjustLiveMode(mode: TrainingMode, eccentricPercent: Int) {
        viewModelScope.launch {
            val live = gateway.liveWorkout.first()
            if (live?.bodyweight == true) return@launch
            val plan = resolveLivePlan(live)
            if (mode == TrainingMode.ECHO && live?.mode != TrainingMode.ECHO) {
                val pid = plan?.planId
                val level = pid?.let { liveEdits[it]?.echoLevel ?: echoLevels[it] ?: plan.echoLevel }
                gateway.adjustNextMode(mode, eccentricPercent)
                level?.let(gateway::adjustEchoLevel)
            } else gateway.adjustNextMode(mode, eccentricPercent)
            editsChanged()
        }
    }

    fun setLiveAmrap(amrap: Boolean) = gateway.setNextAmrap(amrap)

    private val echoLevels = mutableMapOf<String, EchoLevelChoice>()

    fun adjustLiveEchoLevel(level: EchoLevelChoice) {
        gateway.adjustEchoLevel(level)
        viewModelScope.launch {
            val live = gateway.liveWorkout.first()
            val plan = resolveLivePlan(live)
            val planId = plan?.planId ?: return@launch
            echoLevels[planId] = level
            if (!isJustLiftExercise(plan.exercise.id)) {
                liveEdits[planId] = (liveEdits[planId] ?: LiveEdit()).copy(echoLevel = level)
            }
            editsChanged()
        }
    }

    /** On the Continue screen: routine name when this slot has unsaved manual changes. */
    val liveRoutineNudge: StateFlow<String?> = combine(gateway.liveWorkout, _editsVersion) { live, _ ->
        val routine = liveRoutine ?: return@combine null
        if (live?.phase != LivePhase.RESTING) return@combine null
        val pid = livePlanId(live) ?: return@combine null
        if (liveEdits[pid]?.isEmpty != false) null else routine.second
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Puts manual changes for the active slot into the routine now, without altering 1RM. */
    fun saveLiveEditToRoutine() {
        viewModelScope.launch {
            val live = gateway.liveWorkout.first()
            val routineId = liveRoutine?.first ?: return@launch
            val pid = livePlanId(live) ?: return@launch
            val lifter = resolveLiveLifterId(live)
            val edit = liveEdits.remove(pid) ?: return@launch
            if (lifter != null) {
                edit.kgByLifter[lifter]?.let { kg -> baselinePlannedKg[pid to lifter] = kg }
                _pendingWeightDecisions.update { it - (pid to lifter) }
            }
            editsChanged()
            updateRoutine(routineId) { applyEdits(it, mapOf(pid to edit)) }
        }
    }

    private fun applyEdits(routine: Routine, edits: Map<String, LiveEdit>): Routine {
        var items = routine.resolvedItems()
        var overrides = routine.overridesKg
        edits.forEach { (planId, e) ->
            items = items.map { item ->
                if (item.itemId != planId) item
                else {
                    val own = item.settings
                    item.copy(
                        settings = own.copy(
                            reps = e.reps?.let { reps -> reps.takeIf { it != routine.reps } } ?: own.reps,
                            echoLevel = e.echoLevel ?: own.echoLevel
                        )
                    )
                }
            }
            e.kgByLifter.forEach { (lifterId, kg) -> overrides = overrides + (relatedKey(lifterId, planId) to kg) }
        }
        return routine.copy(overridesKg = overrides).withItems(items, routine.supersets)
    }

    fun saveEditsToRoutine() {
        val offer = _routineSaveOffer.value ?: return
        _routineSaveOffer.value = null
        updateRoutine(offer.routineId) { r -> applyEdits(r, offer.edits) }
    }

    fun dismissRoutineSaveOffer() { _routineSaveOffer.value = null }

    init {
        // Queue rest-over audio keyed by monotonic restSessionId (with fallback when host emits 0).
        // Cancel unconditionally when leaving RESTING (skip rest / stop workout), eliminating the 1.5s leak.
        viewModelScope.launch {
            var lastSessionId = -1L
            var endsAt = 0L
            var lastLeft = 0
            gateway.liveWorkout.collect { live ->
                val phase = live?.phase
                val left = if (phase == LivePhase.RESTING) live.restSeconds else 0
                val sid = live?.restSessionId ?: 0L
                val now = nowMillis()
                if (phase == LivePhase.RESTING && left > 0) {
                    val isNewSession = (sid > 0L && sid != lastSessionId) ||
                        (sid == 0L && (endsAt == 0L || left > lastLeft))
                    if (isNewSession) {
                        lastSessionId = sid
                        endsAt = now + left * 1000L
                        val nextLabel = live.nextName.ifBlank { live.exerciseName }
                        CleanSounds.scheduleRestOver(endsAt - now, sid, nextLabel)
                    }
                } else if (phase != LivePhase.RESTING) {
                    if (endsAt != 0L || lastSessionId > 0L) {
                        CleanSounds.cancelRestOver()
                    }
                    endsAt = 0L
                    lastSessionId = -1L
                } else if (endsAt != 0L && left == 0) {
                    // Still in RESTING at 0s (Continue screen): only cancel if skipped well before endsAt.
                    if (now < endsAt - 1_500L) CleanSounds.cancelRestOver()
                    endsAt = 0L
                }
                lastLeft = left
            }
        }
    }

    private val _livePercent = MutableStateFlow<Int?>(null)

    /**
     * Active unresolved [PendingWeightDecision] for the current slot and lifter while resting
     * (or on FINISHED if Autoplay skipped review). Null for Echo, bodyweight, or unchanged weight.
     */
    val currentPendingWeightDecision: StateFlow<PendingWeightDecision?> = combine(
        gateway.liveWorkout,
        _pendingWeightDecisions,
        state
    ) { live, pending, s ->
        if (live == null || live.bodyweight || live.mode == TrainingMode.ECHO || isJustLiftExercise(live.exerciseId)) {
            return@combine null
        }
        if (live.phase == LivePhase.RESTING) {
            val plan = resolveLivePlan(live) ?: return@combine null
            if (plan.exercise.isBodyweight || plan.mode == TrainingMode.ECHO || isJustLiftExercise(plan.exercise.id)) {
                return@combine null
            }
            val lifter = resolveLiveLifterId(live, s) ?: return@combine null
            pending[plan.planId to lifter]?.takeIf { !it.resolved }
        } else if (live.phase == LivePhase.FINISHED) {
            pending.values.firstOrNull { !it.resolved && !isJustLiftExercise(it.exerciseId) }
        } else null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Inline quick-action 1RM value (kg per cable) on the Rest/Continue screen.
     * Diffs against [baselinePlannedKg] (never false-firing on routines with saved overrides)
     * and falls back to 75% when training % is unset.
     */
    val liveOneRepMaxUpdate: StateFlow<Float?> = combine(
        gateway.liveWorkout,
        _livePercent,
        state,
        _pendingWeightDecisions
    ) { live, p, s, pending ->
        if (live == null || live.phase != LivePhase.RESTING || live.loadKg <= 0f || live.bodyweight ||
            live.mode == TrainingMode.ECHO || isJustLiftExercise(live.exerciseId)
        ) {
            return@combine null
        }
        val plan = resolveLivePlan(live) ?: return@combine null
        if (plan.exercise.isBodyweight || plan.mode == TrainingMode.ECHO || isJustLiftExercise(plan.exercise.id)) {
            return@combine null
        }
        val lifter = resolveLiveLifterId(live, s) ?: return@combine null
        pending[plan.planId to lifter]?.takeIf { !it.resolved }?.let { return@combine it.impliedOneRepMaxKg }
        val baseline = baselinePlannedKg[plan.planId to lifter]
            ?: plan.loads.firstOrNull { it.lifterId == lifter }?.weightPerCableKg
            ?: return@combine null
        if (!WeightAdjustment.isMeaningfullyChanged(baseline, live.loadKg)) return@combine null
        val effPct = effectivePercentFor(live, plan, p)
        WeightAdjustment.impliedOneRepMaxKg(live.loadKg, effPct)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Effective % shown alongside the inline 1RM button (defaults to 75 when unset). */
    val liveEffectivePercent: StateFlow<Int> = combine(gateway.liveWorkout, _livePercent) { live, p ->
        if (live == null) p ?: WeightAdjustment.FALLBACK_PERCENT
        else effectivePercentFor(live, resolveLivePlan(live), p)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WeightAdjustment.FALLBACK_PERCENT)

    /**
     * Applies one of the 4 explicit weight-adjustment choices cleanly:
     * - [WeightAdjustmentChoice.UPDATE_ONE_REP_MAX]: updates 1RM only, leaves saved Routine untouched.
     * - [WeightAdjustmentChoice.UPDATE_ROUTINE]: saves adjusted weight to Routine, leaves 1RM untouched.
     * - [WeightAdjustmentChoice.BOTH]: updates 1RM AND syncs Routine (clears static override when new 1RM * routine.% matches adjustedKg).
     * - [WeightAdjustmentChoice.CONTINUE_SESSION_ONLY]: keeps adjustedKg for this session only, no persistent writes.
     */
    fun resolveWeightDecision(decision: PendingWeightDecision, choice: WeightAdjustmentChoice) {
        val key = decision.planId to decision.lifterId
        baselinePlannedKg[key] = decision.adjustedKg
        _pendingWeightDecisions.update { it + (key to decision.copy(resolved = true)) }
        viewModelScope.launch {
            val plan = livePlans.firstOrNull { it.planId == decision.planId }
            val totalSets = plan?.sets?.size ?: 0
            if (totalSets > 0 && decision.adjustedKg > 0f) {
                gateway.setUpcomingLoads(decision.planId, mapOf(decision.lifterId to List(totalSets) { decision.adjustedKg }))
            }
            when (choice) {
                WeightAdjustmentChoice.UPDATE_ONE_REP_MAX -> {
                    store.saveExerciseOneRepMax(decision.lifterId, decision.exerciseId, decision.impliedOneRepMaxKg)
                    liveEdits[decision.planId]?.let { e ->
                        liveEdits[decision.planId] = e.copy(kgByLifter = e.kgByLifter - decision.lifterId)
                    }
                    editsChanged()
                }
                WeightAdjustmentChoice.UPDATE_ROUTINE -> {
                    val rId = decision.routineId ?: liveRoutine?.first
                    if (rId != null) {
                        val existingEdit = liveEdits.remove(decision.planId) ?: LiveEdit()
                        val merged = existingEdit.copy(kgByLifter = existingEdit.kgByLifter + (decision.lifterId to decision.adjustedKg))
                        updateRoutine(rId) { applyEdits(it, mapOf(decision.planId to merged)) }
                        editsChanged()
                    }
                }
                WeightAdjustmentChoice.BOTH -> {
                    store.saveExerciseOneRepMax(decision.lifterId, decision.exerciseId, decision.impliedOneRepMaxKg)
                    val rId = decision.routineId ?: liveRoutine?.first
                    if (rId != null) {
                        val extraEdit = liveEdits.remove(decision.planId)?.copy(kgByLifter = emptyMap())
                        updateRoutine(rId) { r ->
                            val afterExtra = if (extraEdit != null && !extraEdit.isEmpty) applyEdits(r, mapOf(decision.planId to extraEdit)) else r
                            val overrideKey = relatedKey(decision.lifterId, decision.planId)
                            val expectedAtRoutinePct = LoadCalculator.loadForPercent(decision.impliedOneRepMaxKg, afterExtra.percent)
                            val nextOverrides = if (abs(expectedAtRoutinePct - decision.adjustedKg) < LoadCalculator.STEP_KG / 2f) {
                                // Routine tracks the new 1RM directly — drop stale static override.
                                afterExtra.overridesKg - overrideKey
                            } else {
                                // Live % differed from routine % (or sub-50% rounding) — preserve exact weight.
                                afterExtra.overridesKg + (overrideKey to decision.adjustedKg)
                            }
                            afterExtra.copy(overridesKg = nextOverrides)
                        }
                    } else {
                        liveEdits[decision.planId]?.let { e ->
                            liveEdits[decision.planId] = e.copy(kgByLifter = e.kgByLifter - decision.lifterId)
                        }
                    }
                    editsChanged()
                }
                WeightAdjustmentChoice.CONTINUE_SESSION_ONLY -> {
                    liveEdits[decision.planId]?.let { e ->
                        liveEdits[decision.planId] = e.copy(kgByLifter = e.kgByLifter - decision.lifterId)
                    }
                    editsChanged()
                }
            }
        }
    }

    /** Inline quick-action "Update 1RM" button — updates 1RM only without touching the routine. */
    fun updateOneRepMaxFromLive() {
        val existing = currentPendingWeightDecision.value
        if (existing != null) {
            resolveWeightDecision(existing, WeightAdjustmentChoice.UPDATE_ONE_REP_MAX)
            return
        }
        val kg = liveOneRepMaxUpdate.value ?: return
        viewModelScope.launch {
            val live = gateway.liveWorkout.first() ?: return@launch
            val plan = resolveLivePlan(live) ?: return@launch
            val lifter = resolveLiveLifterId(live) ?: return@launch
            val effPct = effectivePercentFor(live, plan, _livePercent.value)
            resolveWeightDecision(
                PendingWeightDecision(
                    planId = plan.planId,
                    exerciseId = plan.exercise.id,
                    exerciseName = plan.exercise.name,
                    lifterId = lifter,
                    plannedKg = baselinePlannedKg[plan.planId to lifter] ?: live.loadKg,
                    adjustedKg = live.loadKg,
                    effectivePercent = effPct,
                    impliedOneRepMaxKg = kg,
                    routineId = liveRoutine?.first,
                    routineName = liveRoutine?.second
                ),
                WeightAdjustmentChoice.UPDATE_ONE_REP_MAX
            )
        }
    }

    init {
        viewModelScope.launch {
            gateway.liveWorkout.map { it?.phase }.distinctUntilChanged().collect { phase ->
                if (phase != null) wasLiveActive = true
                if (phase == LivePhase.SET_DONE && livePlans.isNotEmpty()) {
                    delay(AUTO_REST_DELAY_MS)
                    if (gateway.liveWorkout.first()?.phase == LivePhase.SET_DONE) gateway.proceedFromSummary()
                }
                if (phase == LivePhase.FINISHED) {
                    val routine = liveRoutine
                    if (routine != null && liveEdits.values.any { !it.isEmpty }) {
                        _routineSaveOffer.value = RoutineSaveOffer(routine.first, routine.second, liveEdits.toMap())
                    }
                    liveEdits.clear()
                    liveRoutine = null
                }
                // Guard null cleanup with wasLiveActive so startup null emission on Web never wipes liveRoutine.
                if (phase == null && wasLiveActive) {
                    wasLiveActive = false
                    liveEdits.clear()
                    echoLevels.clear()
                    baselinePlannedKg.clear()
                    _pendingWeightDecisions.value = emptyMap()
                    liveRoutine = null
                    editsChanged()
                }
            }
        }
    }

    private fun finishRoutine(run: RoutineRun) {
        val now = nowMillis()
        updateRoutine(run.routineId) { r ->
            val done = r.copy(lastDoneAt = now)
            val keys = run.reps.keys.toList()
            val targets = keys.map { k -> run.targets[k.substringBefore('|')] ?: r.reps }
            if (Routines.earnsStep(done, now, keys.map { run.reps.getValue(it) }, run.expectedSets, targets)) {
                val up = Routines.raise(done, 1, now)
                up.copy(note = "Raised to ${up.percent}% on ${formatDate(now, "d MMM")}", raisedFrom = done.raisedFrom ?: done.percent)
            } else done
        }
    }

    fun setWorkoutPercent(percent: Int) = editWorkout {
        val to = percent.coerceIn(Routines.MIN_PERCENT, Routines.MAX_PERCENT)
        it.copy(percent = to, overridesKg = Routines.scaleOverrides(it.overridesKg, it.percent, to))
    }

    fun setWorkoutSets(sets: Int) = editWorkout { it.copy(sets = sets.coerceIn(1, 10)) }

    fun setWorkoutReps(reps: Int) = editWorkout { it.copy(reps = reps.coerceIn(1, 50)) }

    fun nudgeWorkoutLoad(lifterId: String, itemId: String, steps: Int) = editWorkout { w ->
        val item = w.items.firstOrNull { it.itemId == itemId } ?: return@editWorkout w
        if (item.exercise.isBodyweight) return@editWorkout w
        val kg = (workoutLoad(lifterId, item, w) + steps * LoadCalculator.STEP_KG)
            .coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG)
        w.copy(overridesKg = w.overridesKg + (relatedKey(lifterId, itemId) to kg))
    }

    private fun prepareWorkoutExercise(exercise: ExerciseCard) {
        if (exercise.isBodyweight) return
        requestEstimates(exercise)
        viewModelScope.launch {
            val last = state.value.activeLifters.mapNotNull { l ->
                runCatching { gateway.lastUsedLoadKg(l.id, exercise) }.getOrNull()?.let { relatedKey(l.id, exercise.id) to it }
            }.toMap()
            _workout.update { it?.copy(lastUsedKg = it.lastUsedKg + last) }
        }
    }

    fun workoutLoad(lifterId: String, item: BuiltItem, w: BuiltWorkout): Float {
        if (item.exercise.isBodyweight) return 0f
        w.overridesKg[relatedKey(lifterId, item.itemId)]?.let { return it }
        val orm = state.value.oneRepMax(lifterId, item.exercise.id)
        return if (orm != null) LoadCalculator.loadForPercent(orm.kg, w.percent)
        else w.lastUsedKg[relatedKey(lifterId, item.exercise.id)] ?: DEFAULT_LOAD_KG
    }

    fun pendingRaise(w: BuiltWorkout): Pair<Int, Int>? {
        val r = routines.value.firstOrNull { it.id == w.routineId } ?: return null
        val from = r.raisedFrom ?: return null
        return (from to w.percent).takeIf { from < w.percent }
    }

    fun startBuiltWorkout(skipRaise: Boolean = false, onStarted: () -> Unit) {
        val built = _workout.value ?: return
        if (built.items.any { it.isMissing }) {
            _workout.update { it?.copy(error = "Swap or remove deleted custom exercises before starting.") }
            return
        }
        val raise = pendingRaise(built)
        val w = if (raise != null && skipRaise) {
            built.copy(percent = raise.first, overridesKg = Routines.scaleOverrides(built.overridesKg, built.percent, raise.first))
        } else built
        if (raise != null && !skipRaise) built.routineId?.let { id -> updateRoutine(id) { it.copy(raisedFrom = null) } }
        val lifters = state.value.activeLifters
        if (lifters.isEmpty() || w.items.isEmpty()) {
            _workout.update { it?.copy(error = if (lifters.isEmpty()) "Choose who's training first." else "Add an exercise first.") }
            return
        }
        val plans = w.items.map { item ->
            val ex = item.exercise
            val bw = ex.isBodyweight
            val own = item.settings
            val setCount = w.setsFor(item)
            val sets = List(setCount) {
                SetSpec(
                    kind = if (!bw && w.amrapFor(item)) SetKind.AMRAP else if (bw && w.amrapFor(item) && own.durationSeconds == null) SetKind.AMRAP else SetKind.REPS,
                    reps = w.repsFor(item),
                    restSeconds = defaultRest
                )
            }
            val ssCfg = item.supersetGroupId?.let { w.supersets[it] }
            SetPlan(
                exercise = ex,
                mode = if (bw) TrainingMode.OLD_SCHOOL else w.modeFor(item),
                percentOfOneRepMax = if (bw) 0 else w.percent,
                sets = sets,
                loads = lifters.map { l -> LifterLoad(l.id, List(sets.size) { workoutLoad(l.id, item, w) }) },
                cableConfig = if (bw) "DOUBLE" else if (ex.cableConfig == "SINGLE") "SINGLE" else "DOUBLE",
                durationSeconds = own.durationSeconds,
                eccentricLoadPercent = own.eccentricPercent ?: 100,
                echoLevel = own.echoLevel ?: EchoLevelChoice.HARDER,
                planId = item.itemId,
                supersetGroupId = item.supersetGroupId,
                supersetTransitionRestSeconds = ssCfg?.transitionRestSeconds ?: SupersetConfig.DEFAULT_TRANSITION_REST,
                supersetRoundRestSeconds = ssCfg?.roundRestSeconds
            )
        }
        val schedule = WorkoutSchedule.build(plans)
        _workout.update { it?.copy(isStarting = true, error = null) }
        gateway.startScheduledWorkout(
            name = w.title,
            schedule = schedule,
            onStarted = {
                _workout.update { it?.copy(isStarting = false) }
                // Timed sets have target 0 so they never fail Progression.ALL_REPS.
                val repSetsTotal = w.items.filter { w.durationFor(it) == null }.sumOf { w.setsFor(it) } * lifters.size
                routineRun = w.routineId?.let { id ->
                    RoutineRun(
                        routineId = id,
                        expectedSets = repSetsTotal,
                        targets = w.items.associate { item ->
                            item.itemId to if (w.durationFor(item) != null) 0 else w.repsFor(item)
                        }
                    )
                }
                startedLive(plans, routine = w.routineId?.let { id -> id to w.title })
                onStarted()
            },
            onFailed = { msg -> _workout.update { it?.copy(isStarting = false, error = msg) } }
        )
    }

    // ---- 1RM test ----

    private val _test = MutableStateFlow<TestState?>(null)
    val test: StateFlow<TestState?> = _test.asStateFlow()

    private var liftersBeforeTest: List<String>? = null

    fun openTest(lifterId: String? = null, exerciseIds: List<String>? = null) {
        val s = state.value
        val lifter = lifterId ?: s.activeLifters.firstOrNull()?.id ?: s.lifters.firstOrNull()?.id ?: return
        val known = s.exercises.map { it.id }.toSet()
        val ids = exerciseIds ?: gateway.oneRepMaxTestExercises.map { it.exerciseId }.filter { it in known }
        if (ids.isEmpty()) return
        val index = if (exerciseIds == null) {
            ids.indexOfFirst { s.oneRepMax(lifter, it)?.source != OneRepMaxSource.BENCHMARK }.coerceAtLeast(0)
        } else 0
        liftersBeforeTest = s.activeLifters.map { it.id }
        _test.value = prepared(lifter, ids, index)
    }

    fun testSelectLifter(lifterId: String) {
        val t = _test.value ?: return
        _test.value = prepared(lifterId, t.exerciseIds, t.index)
    }

    fun testBegin() = updateTest { it.copy(phase = TestPhase.ATTEMPT) }

    fun testNudge(deltaKg: Float) = updateTest {
        it.copy(kg = LoadCalculator.roundToStep(it.kg + deltaKg).coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG))
    }

    fun testRecord(outcome: AttemptOutcome) {
        val t = _test.value ?: return
        viewModelScope.launch {
            val measured = if (t.liftStartedAt == 0L) null else gateway.history.first()
                .filter { it.lifterId == t.lifterId && it.exerciseId == t.exerciseId && it.timestamp >= t.liftStartedAt }
                .mapNotNull { it.topKgPerCable }
                .maxOrNull()
            recordAttempt(outcome, measured)
        }
    }

    private fun recordAttempt(outcome: AttemptOutcome, measuredKg: Float?) = updateTest {
        val attempts = it.attempts + Attempt(it.kg, outcome, measuredKg)
        val fromKnown = it.startReason == OneRepMaxTest.StartReason.KNOWN_ONE_REP_MAX
        if (outcome == AttemptOutcome.MISSED) {
            val nextKg = if (OneRepMaxTest.best(attempts) == null) OneRepMaxTest.next(it.kg, outcome, fromKnown) else it.kg
            it.copy(attempts = attempts, kg = nextKg, phase = TestPhase.RESULT, restEndsAt = 0L, liftStartedAt = 0L)
        } else {
            it.copy(attempts = attempts, kg = OneRepMaxTest.next(it.kg, outcome, fromKnown), restEndsAt = restEnd(), liftStartedAt = 0L)
        }
    }

    fun testTryAgain(kg: Float? = null) = updateTest {
        it.copy(kg = kg ?: it.kg, phase = TestPhase.ATTEMPT, restEndsAt = restEnd())
    }

    fun testLiftOnTrainer(onStarted: () -> Unit) {
        val t = _test.value ?: return
        val exercise = state.value.exercises.firstOrNull { it.id == t.exerciseId } ?: return
        updateTest { it.copy(isStarting = true, liftStartedAt = nowMillis()) }
        gateway.startSingleAttempt(
            t.lifterId, exercise, t.kg,
            onStarted = {
                updateTest { it.copy(isStarting = false) }
                startedLive(emptyList(), routine = null)
                onStarted()
            },
            onFailed = { msg -> updateTest { it.copy(isStarting = false, error = msg) } }
        )
    }

    fun testSave(): Boolean {
        val t = _test.value ?: return true
        val best = t.best ?: return testSkip()
        viewModelScope.launch {
            store.saveOneRepMax(t.lifterId, t.exerciseId, OneRepMax(OneRepMaxTest.oneRepMaxFromTest(best), OneRepMaxSource.BENCHMARK, nowMillis()))
        }
        return advanceTest()
    }

    fun testSkip(): Boolean = advanceTest()

    fun closeTest() {
        _test.value = null
        liftersBeforeTest?.let { if (it.isNotEmpty()) gateway.setActiveLifters(it) }
        liftersBeforeTest = null
    }

    private fun advanceTest(): Boolean {
        val t = _test.value ?: return true
        if (t.isLast) return true
        _test.value = prepared(t.lifterId, t.exerciseIds, t.index + 1)
        return false
    }

    private fun prepared(lifterId: String, ids: List<String>, index: Int): TestState {
        val exId = ids[index]
        val default = gateway.oneRepMaxTestExercises.firstOrNull { it.exerciseId == exId }?.defaultStartKg ?: DEFAULT_LOAD_KG
        val start = OneRepMaxTest.start(state.value.oneRepMax(lifterId, exId), default)
        viewModelScope.launch {
            val ex = state.value.exercises.firstOrNull { it.id == exId }
            val guide = if (ex != null) guideFor(ex) else runCatching { gateway.exerciseGuide(exId) }.getOrNull()?.respectVideoSetting()
            _test.update { if (it?.exerciseId == exId) it.copy(guide = guide) else it }
        }
        return TestState(lifterId, ids, index, TestPhase.INTRO, start.kg, start.reason)
    }

    private fun updateTest(transform: (TestState) -> TestState) {
        _test.update { it?.copy(error = null)?.let(transform) }
    }

    private fun restEnd() = nowMillis() + OneRepMaxTest.REST_SECONDS * 1000L

    fun switchToClassic() = gateway.switchToClassicUi()

    fun setManualOneRepMax(lifterId: String, exerciseId: String, kg: Float?) {
        viewModelScope.launch {
            store.saveExerciseOneRepMax(lifterId, exerciseId, null)
            if (kg == null || kg <= 0f) store.clearOneRepMax(lifterId, exerciseId)
            else store.saveOneRepMax(
                lifterId, exerciseId,
                OneRepMax(LoadCalculator.roundToStep(kg).coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG), OneRepMaxSource.MANUAL, nowMillis())
            )
        }
    }

    // ---- Training % during the workout ----

    val livePercent: StateFlow<Int?> = _livePercent.asStateFlow()

    private fun startedLive(plans: List<SetPlan>, routine: Pair<String, String>?) {
        wasLiveActive = false
        livePlans = plans
        liveEdits.clear()
        echoLevels.clear()
        baselinePlannedKg.clear()
        plans.forEach { plan ->
            if (!plan.exercise.isBodyweight && !isJustLiftExercise(plan.exercise.id)) {
                plan.loads.forEach { load ->
                    baselinePlannedKg[plan.planId to load.lifterId] = load.weightPerCableKg
                }
            }
        }
        _pendingWeightDecisions.value = emptyMap()
        liveRoutine = routine
        _routineSaveOffer.value = null
        _livePercent.value = plans.firstOrNull { !it.exercise.isBodyweight && !isJustLiftExercise(it.exercise.id) }
            ?.percentOfOneRepMax?.takeIf { it > 0 }
        editsChanged()
    }

    /**
     * Changes the training % for the rest of the workout: skips bodyweight plans (never clamping
     * 0f up to 0.5 kg), keys upcoming loads by slot planId, updates baselines, and clears stale
     * manual weight edits so no false-positive routine nudge lingers.
     */
    fun setLivePercent(percent: Int) {
        val p = percent.coerceIn(30, 100)
        if (livePlans.isEmpty()) return
        _livePercent.value = p
        livePlans.forEach { plan ->
            if (plan.exercise.isBodyweight) return@forEach
            val loads = plan.loads.associate { load ->
                val orm = state.value.oneRepMax(load.lifterId, plan.exercise.id)
                val kg = if (orm != null) LoadCalculator.loadForPercent(orm.kg, p)
                else LoadCalculator.roundToStep(load.weightPerCableKg * p / plan.percentOfOneRepMax.coerceAtLeast(1))
                    .coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG)
                baselinePlannedKg[plan.planId to load.lifterId] = kg
                load.lifterId to List(plan.sets.size) { kg }
            }
            gateway.setUpcomingLoads(plan.planId, loads)
            liveEdits[plan.planId]?.let { e -> liveEdits[plan.planId] = e.copy(kgByLifter = emptyMap()) }
        }
        _pendingWeightDecisions.value = emptyMap()
        editsChanged()
    }

    // ---- Accounts ----

    private data class Session(
        val signedIn: String? = null,
        val unlocked: Set<String> = emptySet(),
        val wrongTries: Int = 0,
        val lockedUntil: Long = 0L
    )

    private val session = MutableStateFlow(Session())
    private val sessionRestored = MutableStateFlow(false)

    val account: StateFlow<AccountState?> = combine(
        gateway.lifters,
        store.onboarded,
        store.pinHashes,
        store.tourStatus,
        combine(session, sessionRestored, store.lastAccount) { s, restored, last -> Triple(s, restored, last) }
    ) { lifters, onboarded, pins, tours, (s, restored, last) ->
        val ids = lifters.map { it.id }.toSet()
        if (!restored) null else AccountState(
            onboarded = onboarded,
            signedInId = s.signedIn?.takeIf { it in ids },
            lastAccountId = last?.takeIf { it in ids },
            protectedIds = pins.keys.filter { it in ids }.toSet(),
            unlockedIds = s.unlocked,
            tours = tours.mapValues { TourStatus.parse(it.value) }
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val visibleHistory: StateFlow<List<HistoryEntry>> = combine(history, account) { entries, a ->
        if (a == null) emptyList() else entries.filter { a.canSee(it.lifterId) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            val last = store.lastAccount.first()
            val pins = store.pinHashes.first()
            if (store.onboarded.first() && last != null && last !in pins) {
                session.value = Session(signedIn = last, unlocked = setOf(last))
            }
            sessionRestored.value = true
        }
    }

    fun needsPin(lifterId: String): Boolean = account.value?.needsPin(lifterId) ?: false

    fun checkPin(lifterId: String, pin: String, onOk: () -> Unit, onWrong: (waitSeconds: Int) -> Unit) {
        val waitMs = session.value.lockedUntil - nowMillis()
        if (waitMs > 0) {
            onWrong(((waitMs + 999) / 1000).toInt())
            return
        }
        viewModelScope.launch {
            val stored = store.pinHashes.first()[lifterId]
            val ok = stored == null || withContext(Dispatchers.Default) { PinLock.verify(pin, stored) }
            if (ok) {
                session.update { it.copy(unlocked = it.unlocked + lifterId, wrongTries = 0, lockedUntil = 0L) }
                onOk()
            } else {
                val tries = session.value.wrongTries + 1
                val wait = PinLock.lockoutSeconds(tries)
                session.update {
                    it.copy(wrongTries = tries, lockedUntil = if (wait > 0) nowMillis() + wait * 1000L else 0L)
                }
                onWrong(wait)
            }
        }
    }

    fun signIn(lifterId: String) {
        session.update { it.copy(signedIn = lifterId, unlocked = it.unlocked + lifterId) }
        viewModelScope.launch { store.setLastAccount(lifterId) }
    }

    fun signOut() {
        session.update { Session(wrongTries = it.wrongTries, lockedUntil = it.lockedUntil) }
    }

    fun setPin(lifterId: String, pin: String) {
        if (!PinLock.isValid(pin)) return
        session.update { it.copy(unlocked = it.unlocked + lifterId) }
        viewModelScope.launch {
            val hash = withContext(Dispatchers.Default) { PinLock.hash(pin) }
            store.setPinHash(lifterId, hash)
        }
    }

    fun removePin(lifterId: String) {
        viewModelScope.launch { store.setPinHash(lifterId, null) }
    }

    fun createAccount(name: String, colorArgb: Int, onCreated: (String) -> Unit) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val before = gateway.lifters.first().map { it.id }.toSet()
            gateway.addLifter(name.trim(), colorArgb)
            val created = withTimeoutOrNull(5_000) {
                gateway.lifters.first { list -> list.any { it.id !in before } }
            }?.firstOrNull { it.id !in before } ?: return@launch
            onCreated(created.id)
        }
    }

    fun finishOnboarding(lifterId: String) {
        signIn(lifterId)
        gateway.setActiveLifters(listOf(lifterId))
        viewModelScope.launch { store.setOnboarded(true) }
    }

    fun setTourStatus(lifterId: String, done: Boolean) {
        viewModelScope.launch { store.setTourStatus(lifterId, TourStatus.encode(done, nowMillis())) }
    }

    private fun relatedKey(lifterId: String, exerciseId: String) = "$lifterId$KEY_SEP$exerciseId"

    companion object {
        const val MAX_LIFTERS = 4
        private const val DEFAULT_LOAD_KG = 10f
        private const val KEY_SEP = "::"
        private const val AUTO_REST_DELAY_MS = 1500L

        fun factory(gateway: TrainerGateway, store: CleanUiStore): ViewModelProvider.Factory =
            viewModelFactory { initializer { CleanViewModel(gateway, store) } }
    }
}
