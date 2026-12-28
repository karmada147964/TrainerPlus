package nl.nielsnotsmurf.webapp

import com.example.vitruvianredux.data.baseline.AnchorExerciseConfig
import com.example.vitruvianredux.util.ColorSchemes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nl.nielsnotsmurf.cleanui.gateway.TrainerGateway
import nl.nielsnotsmurf.cleanui.logic.DropSet
import nl.nielsnotsmurf.cleanui.logic.FailureDetector
import nl.nielsnotsmurf.cleanui.logic.WorkoutSchedule
import nl.nielsnotsmurf.cleanui.model.CleanSettings
import nl.nielsnotsmurf.cleanui.model.EchoLevelChoice
import nl.nielsnotsmurf.cleanui.model.ExerciseCard
import nl.nielsnotsmurf.cleanui.model.ExerciseGuide
import nl.nielsnotsmurf.cleanui.model.HistoryEntry
import nl.nielsnotsmurf.cleanui.model.LastPlan
import nl.nielsnotsmurf.cleanui.model.LedScheme
import nl.nielsnotsmurf.cleanui.model.LiftRecord
import nl.nielsnotsmurf.cleanui.model.Lifter
import nl.nielsnotsmurf.cleanui.model.LivePhase
import nl.nielsnotsmurf.cleanui.model.LiveWorkout
import nl.nielsnotsmurf.cleanui.model.SetKind
import nl.nielsnotsmurf.cleanui.model.SetPlan
import nl.nielsnotsmurf.cleanui.model.SetSpec
import nl.nielsnotsmurf.cleanui.model.TestAnchor
import nl.nielsnotsmurf.cleanui.model.TrainerConnection
import nl.nielsnotsmurf.cleanui.model.TrainingMode
import nl.nielsnotsmurf.cleanui.model.WeightUnit
import nl.nielsnotsmurf.cleanui.platform.nowMillis
import nl.nielsnotsmurf.cleanui.sound.WebRestClock
import nl.nielsnotsmurf.cleanui.sound.setWebMediaSkipRestHandler
import nl.nielsnotsmurf.cleanui.trainer.TrainerProtocol
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The browser's TrainerGateway. Profiles, history and settings live in localStorage and the
 * exercise library is the one the app bundles. The trainer and heart rate straps connect over
 * Web Bluetooth with the app's own protocol (TrainerProtocol). Without Web Bluetooth (Safari,
 * iOS home screen), or when the device picker is cancelled, a simulated trainer runs cable sets.
 * Bodyweight sets always execute load-free with zero BLE traffic.
 */
class WebTrainerGateway(private val library: ExerciseLibrary) : TrainerGateway {
    private val scope: CoroutineScope = MainScope()
    private val data = MutableStateFlow(load())
    private val live = MutableStateFlow<LiveWorkout?>(null)

    private fun update(change: (Saved) -> Saved) {
        data.value = change(data.value)
        LocalStorage[STORAGE_KEY] = json.encodeToString(Saved.serializer(), data.value)
    }

    // Profiles

    private val heartRateSensors = MutableStateFlow<Map<String, String>>(emptyMap()) // lifter -> strap name

    override val lifters: Flow<List<Lifter>> = combine(data, heartRateSensors) { d, hr ->
        d.lifters.map { Lifter(it.id, it.name, it.color, heartRateSensor = hr[it.id], heartRateConnected = it.id in hr) }
    }

    override val activeLifterIds: Flow<List<String>> = data.map { d ->
        d.active.filter { id -> d.lifters.any { it.id == id } }.ifEmpty { d.lifters.take(1).map { it.id } }
    }

    override fun setActiveLifters(lifterIds: List<String>) = update { it.copy(active = lifterIds) }

    override fun addLifter(name: String, colorArgb: Int) = update {
        it.copy(lifters = it.lifters + SavedLifter(randomId(), name, colorArgb))
    }

    override fun deleteLifter(lifterId: String) = update { d ->
        if (d.lifters.size <= 1) d else d.copy(lifters = d.lifters.filterNot { it.id == lifterId }, active = d.active - lifterId)
    }

    // Trainer

    private val bluetooth = bluetoothAvailable()
    private var trainer: TrainerLink? = null
    private val repCounters = MutableStateFlow<TrainerProtocol.Reps?>(null)
    private val connectionState = MutableStateFlow<TrainerConnection>(
        if (bluetooth) TrainerConnection.Disconnected else TrainerConnection.Connected(SIMULATED)
    )
    override val connection: Flow<TrainerConnection> = connectionState

    /** Connects on the first cable start, like the app does; a cancelled picker means simulated. */
    private suspend fun ensureTrainer(): Boolean {
        if (!bluetooth || trainer != null || simulating) return true
        connectionState.value = TrainerConnection.Connecting
        leaving = false
        return try {
            val link = (if (pickNext) null else TrainerLink.reconnect(onReps = { repCounters.value = it }, onGone = ::trainerGone))
                ?: run { pickNext = true; TrainerLink.connect(onReps = { repCounters.value = it }, onGone = ::trainerGone) }
            pickNext = false
            trainer = link
            connectionState.value = TrainerConnection.Connected(link?.name ?: SIMULATED)
            WebStats.event(if (link != null) "trainer/connected" else "trainer/simulated")
            true
        } catch (e: Throwable) {
            connectionState.value = TrainerConnection.Failed(e.message ?: "Bluetooth error")
            WebStats.event("trainer/failed")
            false
        }
    }

    private var pickNext = false

    private fun trainerGone() {
        trainer = null
        if (simulating) { leaving = false; return }
        connectionState.value = if (leaving) TrainerConnection.Disconnected else TrainerConnection.Failed("Trainer disconnected")
        leaving = false
        endSet?.complete(Unit)
    }

    override fun connectTrainer() {
        simulating = false
        if (!bluetooth || trainer != null || connectionState.value == TrainerConnection.Connecting) return
        scope.launch { ensureTrainer() }
    }

    private suspend fun awaitTrainer(waiting: LiveWorkout) {
        if (!bluetooth || trainer != null || simulating || connectionState.value is TrainerConnection.Connected) return
        live.value = waiting.copy(phase = LivePhase.STARTING)
        TrainerLink.reconnect(onReps = { repCounters.value = it }, onGone = ::trainerGone)?.let { link ->
            trainer = link
            connectionState.value = TrainerConnection.Connected(link.name)
        }
        if (trainer == null) connectionState.value = TrainerConnection.Failed("Trainer disconnected. Switch it on and tap Connect.")
        while (trainer == null && !simulating && connectionState.value !is TrainerConnection.Connected) delay(300)
    }

    private var leaving = false
    private var simulating = false

    override val canSimulate: Boolean get() = bluetooth

    override fun useSimulatedTrainer() {
        trainer?.let { link -> leaving = true; trainer = null; endSet?.complete(Unit); link.disconnect() }
        simulating = true
        connectionState.value = TrainerConnection.Connected(SIMULATED)
        WebStats.event("trainer/simulated")
    }

    override fun disconnectTrainer() {
        simulating = false
        val link = trainer ?: run {
            if (bluetooth) connectionState.value = TrainerConnection.Disconnected
            return
        }
        leaving = true
        trainer = null
        connectionState.value = TrainerConnection.Disconnected
        endSet?.complete(Unit)
        link.disconnect()
    }

    override fun deleteAllWorkouts() = update { it.copy(history = emptyList()) }

    override val dataPlatform: String get() = "web"

    override suspend fun exportData(): String = json.encodeToString(Saved.serializer(), data.value)

    override suspend fun importData(data: String): Boolean {
        val file = runCatching { json.decodeFromString(Saved.serializer(), data) }.getOrNull() ?: return false
        update { now ->
            val lifterIds = now.lifters.map { it.id }.toSet()
            val historyIds = now.history.map { it.id }.toSet()
            now.copy(
                lifters = now.lifters + file.lifters.filter { it.id !in lifterIds },
                active = now.active.ifEmpty { file.active },
                favorites = now.favorites + file.favorites,
                history = (now.history + file.history.filter { it.id !in historyIds }).sortedByDescending { it.timestamp },
                plans = now.plans + file.plans,
                loads = now.loads + file.loads,
                settings = file.settings
            )
        }
        return true
    }

    override suspend fun importWorkouts(workouts: List<HistoryEntry>): Boolean {
        update { now ->
            val here = now.history.map { it.id }.toSet()
            val added = workouts.filter { it.id !in here }.map {
                SavedHistory(it.id, it.lifterId, it.exerciseId, it.exerciseName, it.timestamp, it.mode, it.sets, it.reps, it.topKgPerCable, it.durationMs, it.groupId)
            }
            now.copy(history = (now.history + added).sortedByDescending { it.timestamp })
        }
        return true
    }

    // Heart rate: one strap per lifter, connected for this browser session.

    private val heartRates = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val heartRateLinks = mutableMapOf<String, HeartRateLink>()

    override val liveHeartRate: Flow<Int?> = combine(heartRates, live) { rates, l ->
        (l?.lifterId ?: data.value.active.firstOrNull())?.let { rates[it] } ?: rates.values.firstOrNull()
    }

    val heartRateAvailable: Boolean get() = bluetooth

    suspend fun pairHeartRate(lifterId: String): String? {
        forgetHeartRate(lifterId)
        val link = HeartRateLink.connect(
            onBpm = { bpm -> heartRates.value = heartRates.value + (lifterId to bpm) },
            onGone = { dropHeartRate(lifterId) }
        ) ?: return null
        heartRateLinks[lifterId] = link
        heartRateSensors.value = heartRateSensors.value + (lifterId to link.name)
        return link.name
    }

    fun forgetHeartRate(lifterId: String) {
        heartRateLinks.remove(lifterId)?.disconnect()
        dropHeartRate(lifterId)
    }

    fun heartRateSensor(lifterId: String): String? = heartRateSensors.value[lifterId]

    private fun dropHeartRate(lifterId: String) {
        heartRateLinks.remove(lifterId)
        heartRates.value = heartRates.value - lifterId
        heartRateSensors.value = heartRateSensors.value - lifterId
    }

    override val weightUnit: Flow<WeightUnit> = data.map { it.settings.unit() }

    // Exercises

    override val exercises: Flow<List<ExerciseCard>> = data.map { d ->
        val last = d.history.groupBy { it.exerciseId }.mapValues { (_, l) -> l.maxOf { it.timestamp } }
        library.cards.map { it.copy(isFavorite = it.id in d.favorites, lastPerformedAt = last[it.id]) }
    }

    override val bestSetsByLifter: Flow<Map<String, List<LiftRecord>>> = data.map { d ->
        d.history.filter { it.topKg != null && it.reps > 0 }.groupBy { it.lifterId }.mapValues { (_, list) ->
            list.groupBy { it.exerciseId }.map { (_, sets) ->
                val best = sets.maxBy { it.topKg!! }
                LiftRecord(best.exerciseId, best.topKg!!, (best.reps / best.sets.coerceAtLeast(1)).coerceAtLeast(1), best.timestamp)
            }
        }
    }

    override suspend fun relatedOneRepMaxKg(lifterId: String, exercise: ExerciseCard): Float? = null

    override val defaultReps: Int get() = data.value.settings.defaultReps

    override suspend fun lastPlan(lifterId: String, exercise: ExerciseCard): LastPlan? =
        data.value.plans["$lifterId|${exercise.id}"]?.toLastPlan()

    override suspend fun toggleFavorite(exerciseId: String) = update {
        it.copy(favorites = if (exerciseId in it.favorites) it.favorites - exerciseId else it.favorites + exerciseId)
    }

    override suspend fun lastUsedLoadKg(lifterId: String, exercise: ExerciseCard): Float? =
        data.value.loads["$lifterId|${exercise.id}"]

    override val oneRepMaxTestExercises: List<TestAnchor> =
        AnchorExerciseConfig.ANCHORS.map { TestAnchor(it.exerciseId, it.conservativeDefaultKg) }

    override suspend fun exerciseGuide(exerciseId: String): ExerciseGuide? = library.guide(exerciseId)

    // History and settings

    override val history: Flow<List<HistoryEntry>> = data.map { d ->
        d.history.sortedByDescending { it.timestamp }.map { it.toEntry() }
    }

    override fun deleteWorkouts(ids: List<String>) = update { d -> d.copy(history = d.history.filterNot { it.id in ids }) }

    override val settings: Flow<CleanSettings> = data.map { it.settings.toClean() }

    override fun updateSettings(transform: (CleanSettings) -> CleanSettings) = update {
        it.copy(settings = SavedSettings.from(transform(it.settings.toClean())))
    }

    override val ledSchemes: List<LedScheme> = ColorSchemes.ALL.map { scheme ->
        LedScheme(scheme.name, scheme.colors.map { c -> (0xFF shl 24) or (c.r shl 16) or (c.g shl 8) or c.b })
    }

    override fun setLedScheme(index: Int) {
        val t = trainer ?: return
        val scheme = ColorSchemes.ALL.getOrElse(index) { ColorSchemes.ALL[0] }
        scope.launch {
            runCatching { t.send(TrainerProtocol.colorScheme(scheme.brightness, scheme.colors.map { (it.r shl 16) or (it.g shl 8) or it.b })) }
        }
    }

    override fun switchToClassicUi() {}

    // Live execution: unified flat WorkoutSchedule for standalone, supersets, duplicates & bodyweight

    override val liveWorkout: Flow<LiveWorkout?> = live

    init {
        scope.launch { live.map { it != null && it.phase != LivePhase.FINISHED }.distinctUntilChanged().collect { ScreenWakeLock.keep(it) } }
        setWebMediaSkipRestHandler { skipRest() }
    }

    private val records = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val personalRecords: Flow<String> = records
    private var job: Job? = null
    private var proceed: CompletableDeferred<Unit>? = null
    private var endSet: CompletableDeferred<Unit>? = null
    private var bwComplete: CompletableDeferred<Int>? = null
    private var skip: CompletableDeferred<Unit>? = null
    private var restSessionCounter = 0L
    private var restAutoAdvancePaused = false

    private var activeSchedule: WorkoutSchedule? = null
    private var cursorTurn: Int? = null
    private var runPlans: MutableList<SetPlan> = mutableListOf()

    /** Per-turn manual overrides keyed by flat turnIndex (collision-free across duplicate exercises). */
    private data class SetOverride(val kg: Float? = null, val reps: Int? = null, val amrap: Boolean? = null)
    private val overrides = mutableMapOf<Int, SetOverride>()

    override fun startExercise(plan: SetPlan, onStarted: () -> Unit, onFailed: (String) -> Unit) =
        startScheduledWorkout(plan.exercise.name, WorkoutSchedule.build(listOf(plan)), onStarted, onFailed)

    override fun startWorkout(name: String, plans: List<SetPlan>, onStarted: () -> Unit, onFailed: (String) -> Unit) =
        startScheduledWorkout(name, WorkoutSchedule.build(plans), onStarted, onFailed)

    override fun startScheduledWorkout(
        name: String,
        schedule: WorkoutSchedule,
        onStarted: () -> Unit,
        onFailed: (String) -> Unit
    ) {
        if (schedule.turns.isEmpty() || schedule.plans.isEmpty()) return onFailed("Nothing to train")
        val hasDuplicates = schedule.plans.size > 1 && schedule.plans.map { it.exercise.id }.distinct().size < schedule.plans.size
        if (!hasDuplicates) {
            schedule.plans.filterNot { it.exercise.isBodyweight }.forEach { remember(it) }
        }
        val firstIsBodyweight = schedule.plans[schedule.turns.first().planIndex].exercise.isBodyweight
        val anyCable = schedule.plans.any { !it.exercise.isBodyweight }
        scope.launch {
            if (anyCable && !firstIsBodyweight && !ensureTrainer()) {
                return@launch onFailed("Couldn't connect to your Vitruvian")
            }
            run(schedule, attempt = false)
            onStarted()
        }
    }

    override fun startSingleAttempt(lifterId: String, exercise: ExerciseCard, kg: Float, onStarted: () -> Unit, onFailed: (String) -> Unit) {
        setActiveLifters(listOf(lifterId))
        val plan = SetPlan(
            exercise = exercise, mode = TrainingMode.OLD_SCHOOL, percentOfOneRepMax = 100,
            sets = listOf(SetSpec(reps = 3, restSeconds = 0)),
            loads = listOf(nl.nielsnotsmurf.cleanui.model.LifterLoad(lifterId, listOf(kg)))
        )
        scope.launch {
            if (!ensureTrainer()) return@launch onFailed("Couldn't connect to your Vitruvian")
            run(WorkoutSchedule.build(listOf(plan)), attempt = true)
            onStarted()
        }
    }

    private fun specFor(turnIndex: Int, spec: SetSpec): SetSpec {
        val o = overrides[turnIndex] ?: return spec
        return spec.copy(
            reps = o.reps ?: spec.reps,
            kind = o.amrap?.let { if (it) SetKind.AMRAP else SetKind.REPS } ?: spec.kind
        )
    }

    private fun run(schedule: WorkoutSchedule, attempt: Boolean) {
        job?.cancel()
        WebRestClock.stop()
        overrides.clear()
        restAutoAdvancePaused = false
        activeSchedule = schedule
        val plans = schedule.plans.toMutableList()
        runPlans = plans
        val turns = schedule.turns
        val lifters = data.value.lifters.associateBy { it.id }

        fun baseFor(turnIdx: Int): LiveWorkout {
            val turn = turns[turnIdx]
            val plan = plans[turn.planIndex]
            val lifter = lifters[turn.lifterId]
            val spec = specFor(turnIdx, plan.sets[turn.setIndex])
            val bw = plan.exercise.isBodyweight
            val isTimed = plan.durationSeconds != null
            val kg = if (bw) 0f else (
                overrides[turnIdx]?.kg
                    ?: plan.loads.firstOrNull { it.lifterId == turn.lifterId }?.setWeightsKg?.let { it.getOrNull(turn.setIndex) ?: it.lastOrNull() }
                    ?: 0f
                )
            val nextTurn = turns.getOrNull(turnIdx + 1)
            val nextName = nextTurn?.let { plans[it.planIndex].exercise.name }.orEmpty()
            return LiveWorkout(
                phase = LivePhase.COUNTDOWN,
                exerciseName = plan.exercise.name,
                targetReps = if (isTimed || spec.kind == SetKind.AMRAP) null else spec.reps,
                loadKg = kg,
                liveLoadKg = kg,
                setNumber = turn.setIndex + 1,
                totalSets = turn.totalSetsForExercise,
                isLastExercise = turnIdx == turns.lastIndex,
                lifterId = turn.lifterId.ifBlank { null },
                lifterName = lifter?.name,
                lifterColorArgb = lifter?.color,
                nextName = nextName,
                bodyweight = bw,
                mode = if (bw) null else plan.mode,
                amrap = !isTimed && spec.kind == SetKind.AMRAP,
                eccentricPercent = plan.eccentricLoadPercent,
                isTimed = isTimed,
                timerRemainingSeconds = plan.durationSeconds,
                timerTotalSeconds = plan.durationSeconds,
                planId = turn.planId,
                exerciseId = turn.exerciseId,
                supersetLabel = turn.supersetLabel,
                isTransitionRest = turn.isTransitionRest
            )
        }

        job = scope.launch {
            val groupId = randomId()
            // Key history tracking by (planIndex, lifterId) so duplicate exercise slots log independently.
            val started = mutableMapOf<Int, Long>()
            val done = mutableMapOf<Pair<Int, String>, Triple<Int, Int, Float>>() // (planIndex, lifter) -> (setsDone, reps, topKg)
            var tIdx = 0
            var lastReps: Int? = null
            fun upcoming(idx: Int, fallback: LiveWorkout): LiveWorkout =
                if (idx in turns.indices) baseFor(idx).copy(lastReps = lastReps)
                else fallback.copy(lastReps = lastReps)

            if (!attempt) {
                cursorTurn = 0
                rest(0, hold = true, isTransition = false) { c -> upcoming(c, baseFor(0)) }
                tIdx = cursorTurn ?: 0
            }

            while (tIdx in turns.indices) {
                val turn = turns[tIdx]
                val plan = plans[turn.planIndex]
                val spec = specFor(tIdx, plan.sets[turn.setIndex])
                val base = baseFor(tIdx)
                val lifterId = base.lifterId.orEmpty()
                val bw = plan.exercise.isBodyweight

                val reps: Int? = if (bw) {
                    val begun = started.getOrPut(turn.planIndex) { nowMillis() }
                    val completed = runBodyweight(base, plan)
                    val prev = done[turn.planIndex to lifterId]
                    val nextSets = (prev?.first ?: 0) + 1
                    val nextReps = (prev?.second ?: 0) + completed
                    done[turn.planIndex to lifterId] = Triple(nextSets, nextReps, 0f)
                    if (lifterId.isNotEmpty()) {
                        record(groupId, lifterId, plan, nextSets, nextReps, 0f, nowMillis() - begun)
                    }
                    completed
                } else {
                    awaitTrainer(base)
                    for (c in 3 downTo 1) { live.value = base.copy(countdown = c); delay(1000) }
                    val begun = started.getOrPut(turn.planIndex) { nowMillis() }
                    val link = trainer
                    val cableReps: Int? = when {
                        link != null -> try {
                            lift(link, base, spec, plan).takeIf { trainer != null }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            if (trainer === link) trainerGone()
                            null
                        }
                        bluetooth && connectionState.value != TrainerConnection.Connected(SIMULATED) -> null
                        else -> simulate(base, spec)
                    }
                    if (cableReps != null) {
                        val prev = done[turn.planIndex to lifterId]
                        val nextSets = (prev?.first ?: 0) + 1
                        val nextReps = (prev?.second ?: 0) + cableReps
                        val nextTop = maxOf(prev?.third ?: 0f, live.value?.loadKg ?: base.loadKg)
                        done[turn.planIndex to lifterId] = Triple(nextSets, nextReps, nextTop)
                        if (lifterId.isNotEmpty()) {
                            record(groupId, lifterId, plan, nextSets, nextReps, nextTop, nowMillis() - begun)
                        }
                    }
                    cableReps
                }

                if (reps == null) {
                    cursorTurn = tIdx
                    rest(0, hold = true, isTransition = false) { c -> upcoming(c, base) }
                    tIdx = cursorTurn ?: break
                    continue
                }

                if (attempt) { live.value = null; return@launch }
                if (tIdx == turns.lastIndex) break

                val go = CompletableDeferred<Unit>()
                proceed = go
                live.value = live.value?.copy(phase = LivePhase.SET_DONE, doneReps = reps)
                go.await()
                lastReps = reps
                cursorTurn = schedule.nextTurn(tIdx, 1)
                val restSec = turn.restAfterSeconds
                val hold = !data.value.settings.autoplay
                if (restSec > 0 || hold) {
                    rest(restSec, hold = hold, isTransition = turn.isTransitionRest) { c -> upcoming(c, base) }
                }
                tIdx = cursorTurn ?: break
            }

            cursorTurn = null
            activeSchedule = null
            live.value = live.value?.copy(phase = LivePhase.FINISHED)
            if (!attempt) WebStats.event("workout/finished")
        }
    }

    /**
     * Zero-BLE bodyweight set execution:
     * - Timed sets run on wall-clock [WebRestClock] and finish automatically or on Finish early.
     * - Rep-based sets wait cleanly for the user to tap Done with their completed reps.
     */
    private suspend fun runBodyweight(base: LiveWorkout, plan: SetPlan): Int {
        val duration = plan.durationSeconds
        val done = CompletableDeferred<Int>().also { bwComplete = it }
        val end = CompletableDeferred<Unit>().also { endSet = it }
        if (duration != null) {
            val totalSec = duration.coerceIn(5, 600)
            val sid = ++restSessionCounter
            val endsAt = nowMillis() + totalSec * 1000L
            var remSec = totalSec
            val unTick = WebRestClock.onTick { id, sec ->
                if (id == sid) {
                    remSec = sec
                    live.value = base.copy(
                        phase = LivePhase.LIFTING,
                        bodyweight = true,
                        isTimed = true,
                        loadKg = 0f,
                        liveLoadKg = 0f,
                        timerRemainingSeconds = sec,
                        timerTotalSeconds = totalSec
                    )
                }
            }
            val unExp = WebRestClock.onExpired { id, _ ->
                if (id == sid) done.complete(0)
            }
            try {
                live.value = base.copy(
                    phase = LivePhase.LIFTING,
                    bodyweight = true,
                    isTimed = true,
                    loadKg = 0f,
                    liveLoadKg = 0f,
                    timerRemainingSeconds = totalSec,
                    timerTotalSeconds = totalSec
                )
                WebRestClock.start(sid, endsAt, beepLeadMs = 3_000)
                while (!done.isCompleted && !end.isCompleted) {
                    val left = ((endsAt - nowMillis() + 999) / 1000).toInt().coerceAtLeast(0)
                    if (left != remSec) {
                        remSec = left
                        live.value = live.value?.copy(timerRemainingSeconds = left)
                    }
                    if (left == 0) break
                    delay(150)
                }
            } finally {
                unTick()
                unExp()
                WebRestClock.stop()
                if (bwComplete === done) bwComplete = null
                if (endSet === end) endSet = null
            }
            return 0
        } else {
            live.value = base.copy(
                phase = LivePhase.LIFTING,
                bodyweight = true,
                isTimed = false,
                loadKg = 0f,
                liveLoadKg = 0f
            )
            return try {
                done.await().coerceAtLeast(0)
            } finally {
                if (bwComplete === done) bwComplete = null
                if (endSet === end) endSet = null
            }
        }
    }

    private suspend fun lift(t: TrainerLink, base: LiveWorkout, spec: SetSpec, plan: SetPlan): Int {
        val amrap = spec.kind == SetKind.AMRAP
        var warmupTarget = data.value.settings.warmupReps.coerceIn(1, 3)
        TrainerProtocol.oldSchoolRamp = data.value.settings.oldSchoolRamp
        TrainerProtocol.oldSchoolEccentricPercent = data.value.settings.oldSchoolEccentricPercent
        val dropKg = if (plan.mode == TrainingMode.OLD_SCHOOL && !amrap) DropSet.dropKg(data.value.settings.dropSetIndex, data.value.settings.unit()) else 0f
        val dropSet = dropKg > 0f
        var drops = 0
        var carried = 0
        fun frame(kg: Float) = if (plan.mode == TrainingMode.ECHO) {
            TrainerProtocol.echoControl(TrainerProtocol.EchoLevel.valueOf(plan.echoLevel.name), warmupTarget, spec.reps, amrap, plan.eccentricLoadPercent)
        } else {
            TrainerProtocol.programParams(spec.reps, warmupTarget, amrap || dropSet, plan.mode.profile(), kg, plan.progressionKg)
        }
        val end = CompletableDeferred<Unit>().also { endSet = it }
        var sentKg = base.loadKg
        var warmup = 0
        var working = 0
        var counters: TrainerProtocol.Reps? = null
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        var last: TrainerProtocol.Sample? = null
        var lastAt = 0L
        var powerSum = 0f
        var powerCount = 0
        val failure = FailureDetector(stopAtBottom = amrap || dropSet)
        var autoStop: Int? = null
        suspend fun begin() {
            repCounters.value = null
            counters = null
            t.send(TrainerProtocol.init())
            delay(50)
            t.send(frame(sentKg))
            delay(100)
        }
        try {
            begin()
            live.value = base.copy(phase = LivePhase.LIFTING, warmupTarget = warmupTarget, warmupDone = false)
            while (!end.isCompleted) {
                val shown = live.value ?: break
                if (shown.loadKg != sentKg && warmup < warmupTarget) { sentKg = shown.loadKg; warmup = 0; working = 0; begin() }
                if (restart) {
                    restart = false; warmup = 0; working = 0; low = Float.MAX_VALUE; high = -Float.MAX_VALUE; failure.reset(); begin()
                    live.value = live.value?.copy(reps = 0, doneReps = 0, warmupReps = 0, warmupDone = false)
                }
                val now = nowMillis()
                val sample = t.readSample()
                val reps = repCounters.value
                if (reps != null && reps != counters) {
                    if (reps.isLegacy) {
                        val ups = (reps.up - (counters?.up ?: reps.up)).coerceAtLeast(0)
                        repeat(ups) { if (warmup < warmupTarget) warmup++ else working++ }
                    } else {
                        warmup = reps.romCount.coerceAtMost(warmupTarget)
                        working = reps.setCount
                    }
                    counters = reps
                }
                var power = shown.avgPower
                if (sample != null) {
                    low = minOf(low, sample.positionA)
                    high = maxOf(high, sample.positionA)
                    val prev = last
                    if (prev != null && now > lastAt) {
                        val seconds = (now - lastAt) / 1000f
                        val va = abs(sample.positionA - prev.positionA) / 1000f / seconds
                        val vb = abs(sample.positionB - prev.positionB) / 1000f / seconds
                        power = (sample.loadA * va + sample.loadB * vb) * 9.81f
                        powerSum += power
                        powerCount++
                    }
                    last = sample
                    lastAt = now
                    if (warmup >= warmupTarget) autoStop = failure.update(maxOf(sample.positionA, sample.positionB), now)
                }
                live.value = shown.copy(
                    reps = working, doneReps = working, warmupReps = warmup,
                    warmupDone = warmup >= warmupTarget,
                    liveLoadKg = sample?.let { maxOf(it.loadA, it.loadB) } ?: shown.liveLoadKg,
                    position = if (high - low > 1f && sample != null) ((sample.positionA - low) / (high - low)).coerceIn(0f, 1f) else null,
                    peakPower = maxOf(shown.peakPower, power),
                    avgPower = if (powerCount > 0) powerSum / powerCount else 0f,
                    autoStopSeconds = autoStop
                )
                if (dropSet) {
                    live.value = live.value?.copy(reps = carried + working, doneReps = carried + working)
                    if (failure.shouldStop) {
                        val next = DropSet.next(sentKg, dropKg, drops)
                        if (next == null) break
                        carried += working; working = 0; warmupTarget = 1; warmup = 0; drops++
                        sentKg = next; failure.reset(); autoStop = null
                        live.value = live.value?.copy(loadKg = next, autoStopSeconds = null)
                        begin()
                        continue
                    }
                } else {
                    if (!amrap && working >= spec.reps) break
                    if (failure.shouldStop) break
                }
                delay(100)
            }
        } finally {
            withContext(NonCancellable) { runCatching { t.send(TrainerProtocol.reset()) } }
        }
        return carried + working
    }

    private suspend fun simulate(base: LiveWorkout, spec: SetSpec): Int {
        val target = if (spec.kind == SetKind.AMRAP) 12 else spec.reps
        val end = CompletableDeferred<Unit>().also { endSet = it }
        var reps = 0
        live.value = base.copy(phase = LivePhase.LIFTING)
        val start = nowMillis()
        while (reps < target && !end.isCompleted) {
            delay(80)
            val t = (nowMillis() - start) / REP_MS.toDouble()
            reps = t.toInt().coerceAtMost(target)
            val position = ((1 - kotlin.math.cos(2 * PI * t)) / 2).toFloat()
            val power = (base.loadKg * 9.81f * 2 * (0.6f + 0.4f * sin(PI * t).toFloat().let { if (it < 0) -it else it }))
            live.value = live.value?.copy(
                reps = reps, position = position, doneReps = reps,
                peakPower = maxOf(live.value?.peakPower ?: 0f, power), avgPower = power
            )
        }
        return reps
    }

    /**
     * Rest before the turn at [cursorTurn], backed by [WebRestClock] (same-origin Web Worker +
     * visibilitychange resync) with monotonic [LiveWorkout.restSessionId] so background beeps and
     * notifications stay anchored to wall-clock time.
     */
    private suspend fun rest(
        seconds: Int,
        hold: Boolean,
        isTransition: Boolean,
        upcoming: (Int) -> LiveWorkout
    ) {
        val s = CompletableDeferred<Unit>().also { skip = it }
        val sid = ++restSessionCounter
        val endsAt = nowMillis() + seconds.coerceAtLeast(0) * 1000L
        var expired = seconds <= 0
        val unTick = WebRestClock.onTick { id, sec ->
            if (id == sid) {
                val c = cursorTurn ?: return@onTick
                live.value = upcoming(c).copy(
                    phase = LivePhase.RESTING,
                    restSeconds = sec,
                    restSessionId = sid,
                    isTransitionRest = isTransition && sec > 0
                )
            }
        }
        val unExp = WebRestClock.onExpired { id, _ ->
            if (id == sid) {
                expired = true
                if (!hold && !restAutoAdvancePaused) s.complete(Unit)
            }
        }
        try {
            if (seconds > 0) {
                WebRestClock.start(sid, endsAt, beepLeadMs = 3_000)
            }
            while (!s.isCompleted) {
                val c = cursorTurn ?: return
                val left = ((endsAt - nowMillis() + 999) / 1000).toInt().coerceAtLeast(0)
                if (left == 0) expired = true
                if (expired && !hold && !restAutoAdvancePaused) return
                live.value = upcoming(c).copy(
                    phase = LivePhase.RESTING,
                    restSeconds = left,
                    restSessionId = sid,
                    isTransitionRest = isTransition && left > 0
                )
                delay(150)
            }
        } finally {
            unTick()
            unExp()
            if (seconds > 0) WebRestClock.stop()
            if (skip === s) skip = null
        }
    }

    private fun move(delta: Int, byExercise: Boolean) {
        val schedule = activeSchedule ?: return
        val c = cursorTurn ?: return
        if (live.value?.phase != LivePhase.RESTING) return
        cursorTurn = if (byExercise) schedule.moveBlock(c, delta) else schedule.nextTurn(c, delta)
    }

    override fun moveSet(delta: Int) = move(delta, byExercise = false)
    override fun moveExercise(delta: Int) = move(delta, byExercise = true)

    private fun remember(plan: SetPlan) = update { d ->
        val saved = SavedPlan.from(plan)
        d.copy(
            plans = d.plans + plan.loads.map { "${it.lifterId}|${plan.exercise.id}" to saved },
            loads = d.loads + plan.loads.map { "${it.lifterId}|${plan.exercise.id}" to it.weightPerCableKg }
        )
    }

    /** Saves the slot so far for this lifter; duplicate slots in one workout get distinct history entries. */
    private fun record(
        groupId: String,
        lifterId: String,
        plan: SetPlan,
        setsDone: Int,
        reps: Int,
        topKg: Float,
        durationMs: Long
    ) {
        val bw = plan.exercise.isBodyweight
        val recordId = "${groupId}_${lifterId}_${plan.planId}"
        val same = { h: SavedHistory -> h.id == recordId }
        val existing = data.value.history.firstOrNull(same)
        if (!bw && plan.mode != TrainingMode.ECHO && topKg > 0f) {
            val best = data.value.history
                .filter { it.lifterId == lifterId && it.exerciseId == plan.exercise.id && !same(it) }
                .mapNotNull { it.topKg }
                .maxOrNull()
            if (best != null && topKg > best && topKg > (existing?.topKg ?: 0f)) {
                records.tryEmit("${plan.exercise.name} · ${topKg} kg")
            }
        }
        update {
            it.copy(
                history = it.history.filterNot(same) + SavedHistory(
                    id = recordId,
                    lifterId = lifterId,
                    exerciseId = plan.exercise.id,
                    exerciseName = plan.exercise.name,
                    timestamp = existing?.timestamp ?: nowMillis(),
                    mode = if (bw) "Bodyweight" else plan.mode.label,
                    sets = setsDone.coerceAtLeast(1),
                    reps = reps,
                    topKg = if (bw || plan.mode == TrainingMode.ECHO) null else topKg.takeIf { kg -> kg > 0f },
                    durationMs = durationMs,
                    groupId = groupId
                )
            )
        }
    }

    override fun skipRest() { skip?.complete(Unit) }

    override fun completeBodyweightSet(completedReps: Int) {
        bwComplete?.complete(completedReps.coerceAtLeast(0))
        endSet?.complete(Unit)
    }

    override fun pauseRestAutoAdvance(paused: Boolean) {
        restAutoAdvancePaused = paused
    }

    override fun adjustLiveWeight(perCableKg: Float) {
        if (live.value?.bodyweight == true) return
        val c = cursorTurn
        if (live.value?.phase == LivePhase.RESTING && c != null) {
            overrides[c] = (overrides[c] ?: SetOverride()).copy(kg = perCableKg)
            live.value = live.value?.copy(loadKg = perCableKg)
            return
        }
        live.value = live.value?.copy(loadKg = perCableKg, liveLoadKg = perCableKg)
    }

    override fun adjustNextReps(reps: Int) {
        val schedule = activeSchedule ?: return
        val c = cursorTurn ?: return
        if (live.value?.phase != LivePhase.RESTING || c !in schedule.turns.indices) return
        val targetPlanIndex = schedule.turns[c].planIndex
        val clamped = reps.coerceIn(1, 50)
        for (t in c until schedule.turns.size) {
            if (schedule.turns[t].planIndex == targetPlanIndex) {
                overrides[t] = (overrides[t] ?: SetOverride()).copy(reps = clamped)
            }
        }
        live.value = live.value?.copy(targetReps = clamped)
    }

    override fun adjustEchoLevel(level: EchoLevelChoice) {
        val schedule = activeSchedule ?: return
        val c = cursorTurn ?: return
        if (live.value?.phase != LivePhase.RESTING || c !in schedule.turns.indices) return
        val pIdx = schedule.turns[c].planIndex
        if (pIdx in runPlans.indices) runPlans[pIdx] = runPlans[pIdx].copy(echoLevel = level)
    }

    override fun adjustNextMode(mode: TrainingMode, eccentricPercent: Int) {
        val schedule = activeSchedule ?: return
        val c = cursorTurn ?: return
        if (live.value?.phase != LivePhase.RESTING || c !in schedule.turns.indices) return
        val pIdx = schedule.turns[c].planIndex
        if (pIdx in runPlans.indices && !runPlans[pIdx].exercise.isBodyweight) {
            runPlans[pIdx] = runPlans[pIdx].copy(mode = mode, eccentricLoadPercent = eccentricPercent.coerceIn(0, 150))
        }
    }

    override fun setNextAmrap(amrap: Boolean) {
        val c = cursorTurn ?: return
        if (live.value?.phase != LivePhase.RESTING) return
        overrides[c] = (overrides[c] ?: SetOverride()).copy(amrap = amrap)
    }

    override fun setUpcomingLoads(planId: String, loadsByLifter: Map<String, List<Float>>) {
        val plans = runPlans
        val schedule = activeSchedule
        val matched = plans.indices.filter { plans[it].planId == planId }
            .ifEmpty { plans.indices.filter { plans[it].exercise.id == planId } }
        matched.forEach { i ->
            val plan = plans[i]
            if (plan.exercise.isBodyweight) return@forEach
            plans[i] = plan.copy(loads = plan.loads.map { l -> loadsByLifter[l.lifterId]?.let { l.copy(setWeightsKg = it) } ?: l })
            if (schedule != null) {
                schedule.turns.forEach { turn ->
                    if (turn.planIndex == i && turn.lifterId in loadsByLifter) {
                        overrides[turn.turnIndex]?.let { o -> overrides[turn.turnIndex] = o.copy(kg = null) }
                    }
                }
            }
        }
    }

    override fun proceedFromSummary() { proceed?.complete(Unit) }

    override fun stopWorkout() {
        job?.cancel()
        WebRestClock.stop()
        bwComplete?.cancel()
        endSet?.complete(Unit)
        skip?.complete(Unit)
        proceed?.complete(Unit)
        cursorTurn = null
        activeSchedule = null
        restAutoAdvancePaused = false
        live.value = null
    }

    override fun advanceToNextExercise() { skip?.complete(Unit) }

    override fun resetForNewWorkout() {
        stopWorkout()
    }

    override fun finishSetEarly() {
        val current = live.value
        if (current?.bodyweight == true && !current.isTimed) {
            bwComplete?.complete(current.targetReps ?: 0)
        } else {
            bwComplete?.complete(0)
        }
        endSet?.complete(Unit)
    }

    override fun restartSet() { restart = true }
    private var restart = false

    private fun TrainingMode.profile() = when (this) {
        TrainingMode.PUMP -> TrainerProtocol.Profile.PUMP
        TrainingMode.TUT -> TrainerProtocol.Profile.TUT
        TrainingMode.TUT_BEAST -> TrainerProtocol.Profile.TUT_BEAST
        TrainingMode.ECCENTRIC_ONLY -> TrainerProtocol.Profile.ECCENTRIC_ONLY
        else -> TrainerProtocol.Profile.OLD_SCHOOL
    }

    private companion object {
        const val STORAGE_KEY = "web_gateway"
        const val SIMULATED = "Simulated trainer"
        const val REP_MS = 2200L
        val json = Json { ignoreUnknownKeys = true }

        fun load(): Saved = runCatching { json.decodeFromString(Saved.serializer(), LocalStorage[STORAGE_KEY]!!) }.getOrDefault(Saved())
    }
}

@Serializable
private data class Saved(
    val lifters: List<SavedLifter> = emptyList(),
    val active: List<String> = emptyList(),
    val favorites: Set<String> = emptySet(),
    val history: List<SavedHistory> = emptyList(),
    val plans: Map<String, SavedPlan> = emptyMap(),
    val loads: Map<String, Float> = emptyMap(),
    val settings: SavedSettings = SavedSettings()
)

@Serializable
private data class SavedLifter(val id: String, val name: String, val color: Int)

@Serializable
private data class SavedHistory(
    val id: String, val lifterId: String, val exerciseId: String, val exerciseName: String,
    val timestamp: Long, val mode: String, val sets: Int, val reps: Int, val topKg: Float?,
    val durationMs: Long, val groupId: String
) {
    fun toEntry() = HistoryEntry(id, lifterId, exerciseName, timestamp, mode, sets, reps, topKg, durationMs, groupId = groupId, exerciseId = exerciseId)
}

@Serializable
private data class SavedSet(val amrap: Boolean, val reps: Int, val percent: Int?, val rest: Int)

@Serializable
private data class SavedPlan(
    val mode: String, val sets: List<SavedSet>, val duration: Int?, val cable: String,
    val eccentric: Int, val echo: String, val progression: Float
) {
    fun toLastPlan() = LastPlan(
        mode = runCatching { TrainingMode.valueOf(mode) }.getOrDefault(TrainingMode.OLD_SCHOOL),
        sets = sets.map { SetSpec(if (it.amrap) SetKind.AMRAP else SetKind.REPS, it.reps, it.percent, it.rest) },
        durationSeconds = duration, cableConfig = cable, eccentricLoadPercent = eccentric,
        echoLevel = runCatching { EchoLevelChoice.valueOf(echo) }.getOrDefault(EchoLevelChoice.HARDER),
        progressionKg = progression
    )

    companion object {
        fun from(p: SetPlan) = SavedPlan(
            p.mode.name, p.sets.map { SavedSet(it.kind == SetKind.AMRAP, it.reps, it.percent, it.restSeconds) },
            p.durationSeconds, p.cableConfig, p.eccentricLoadPercent, p.echoLevel.name, p.progressionKg
        )
    }
}

@Serializable
private data class SavedSettings(
    val lb: Boolean = false, val defaultReps: Int = 10, val defaultSets: Int = 3, val defaultPercent: Int = 60,
    val autoplay: Boolean = false, val stopAtTop: Boolean = false, val beeps: Boolean = true, val videos: Boolean = true,
    val warmupReps: Int = 3, val defaultAmrap: Boolean = false, val defaultRest: Int = 90,
    val oldSchoolRamp: Boolean = false,
    val oldSchoolEccentricPercent: Int = 100, val dropSetIndex: Int = 0
) {
    fun unit() = if (lb) WeightUnit.LB else WeightUnit.KG
    fun toClean() = CleanSettings(unit(), defaultReps, defaultSets, defaultPercent, autoplay, stopAtTop, warmupReps, beeps, videos, defaultAmrap, defaultRest, oldSchoolRamp, oldSchoolEccentricPercent.coerceIn(50, 150), dropSetIndex.coerceIn(0, 4))

    companion object {
        fun from(s: CleanSettings) = SavedSettings(
            s.unit == WeightUnit.LB, s.defaultReps, s.defaultSets, s.defaultPercent, s.autoplay, s.stopAtTop, s.beeps, s.videos, s.warmupReps, s.defaultAmrap,
            s.defaultRestSeconds.coerceIn(15, 600), s.oldSchoolRamp,
            s.oldSchoolEccentricPercent, s.dropSetIndex
        )
    }
}
