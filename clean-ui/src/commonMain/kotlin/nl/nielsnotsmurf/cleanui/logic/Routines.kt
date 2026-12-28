package nl.nielsnotsmurf.cleanui.logic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import nl.nielsnotsmurf.cleanui.model.EchoLevelChoice
import nl.nielsnotsmurf.cleanui.model.TrainingMode
import kotlin.math.max

/** How a routine's load goes up by itself. It is checked each time the routine is finished. */
enum class Progression {
    /** Only by hand. */
    OFF,
    /** Once every [Routine.everyWeeks] weeks. */
    WEEKS,
    /** After a session where every set reached the target reps. */
    ALL_REPS
}

/**
 * What one exercise of a routine (or built workout) does differently from the routine's own
 * mode, sets and reps. A null field follows the routine.
 */
data class ExerciseSettings(
    val mode: TrainingMode? = null,
    val sets: Int? = null,
    val reps: Int? = null,
    /** Echo only: how hard the trainer pushes back. */
    val echoLevel: EchoLevelChoice? = null,
    /** Echo only: the load on the way down (eccentric / retract), 0-150 % of the way up. */
    val eccentricPercent: Int? = null,
    /** AMRAP: every set goes to failure. */
    val amrap: Boolean? = null,
    /** Timed sets duration in seconds (5..300); null means rep-based. */
    val durationSeconds: Int? = null
) {
    val isDefault: Boolean
        get() = mode == null && sets == null && reps == null && echoLevel == null &&
            eccentricPercent == null && amrap == null && durationSeconds == null
}

/** Rest configuration for a contiguous superset group of 2+ routine items. */
data class SupersetConfig(
    val id: String,
    /** Rest between exercises inside a superset round (0..60s). */
    val transitionRestSeconds: Int = DEFAULT_TRANSITION_REST,
    /** Rest after finishing a full round of the superset (0..600s); null uses app default rest. */
    val roundRestSeconds: Int? = null
) {
    companion object {
        const val MIN_TRANSITION_REST = 0
        const val MAX_TRANSITION_REST = 60
        const val DEFAULT_TRANSITION_REST = 15
    }
}

/**
 * One slot inside a routine. Using a unique [itemId] allows adding the same exercise multiple
 * times with independent settings, loads, live edits, and superset grouping.
 */
data class RoutineItem(
    val itemId: String,
    val exerciseId: String,
    val fallbackName: String = "",
    val settings: ExerciseSettings = ExerciseSettings(),
    val supersetGroupId: String? = null
)

/**
 * A saved workout: its exercises (as per-slot [items]), optional [supersets], sets, reps and load
 * as % of each lifter's 1RM, so the loads follow the 1RM test like everywhere else.
 */
data class Routine(
    val id: String,
    val name: String,
    val exerciseIds: List<String>,
    val percent: Int = 60,
    val sets: Int = 3,
    val reps: Int = 10,
    /** "lifterId::itemId" (or legacy "lifterId::exerciseId") -> load set by hand; moves with %. */
    val overridesKg: Map<String, Float> = emptyMap(),
    val progression: Progression = Progression.OFF,
    /** Points of 1RM % added per step. */
    val stepPercent: Int = 2,
    val everyWeeks: Int = 2,
    /** When the % last went up by itself, or when progression was (re)set; the weekly clock runs from here. */
    val lastRaisedAt: Long = 0L,
    val lastDoneAt: Long? = null,
    /** What the last automatic step did, shown on the routine ("Raised to 64% on 3 Nov"). */
    val note: String? = null,
    /** The base training mode; each exercise can use another one in [items] / [perExercise]. */
    val mode: TrainingMode = TrainingMode.OLD_SCHOOL,
    /** Legacy exerciseId -> settings map (kept for backwards compatibility with callers/tests). */
    val perExercise: Map<String, ExerciseSettings> = emptyMap(),
    /** AMRAP on top of the mode: every set goes to failure and stops by itself. */
    val amrap: Boolean = false,
    /**
     * The % before the last automatic raise, until the lifter accepts it ("Let's go") when
     * starting the routine; null when there's nothing to confirm.
     */
    val raisedFrom: Int? = null,
    /** Per-slot items (v2). When empty, [resolvedItems] synthesizes slots from [exerciseIds] + [perExercise]. */
    val items: List<RoutineItem> = emptyList(),
    /** Superset configurations keyed by [SupersetConfig.id]. */
    val supersets: Map<String, SupersetConfig> = emptyMap()
) {
    /** Canonical ordered slots; seamlessly upgrades legacy v1 routines lacking [items]. */
    fun resolvedItems(): List<RoutineItem> {
        if (items.isNotEmpty()) return items
        return exerciseIds.mapIndexed { idx, exId ->
            RoutineItem(
                itemId = Routines.legacyItemId(idx, exId),
                exerciseId = exId,
                settings = perExercise[exId] ?: ExerciseSettings()
            )
        }
    }

    /** Looks up a manual override for [lifterId] and [item], with legacy exerciseId fallback. */
    fun overrideFor(lifterId: String, item: RoutineItem): Float? =
        overridesKg["$lifterId::${item.itemId}"]
            ?: overridesKg["$lifterId::${item.exerciseId}"]?.takeIf { items.isEmpty() }

    /** Returns a copy with normalized [newItems] and [newSupersets], keeping legacy mirrors in sync. */
    fun withItems(
        newItems: List<RoutineItem>,
        newSupersets: Map<String, SupersetConfig> = supersets
    ): Routine {
        val (normItems, normSupersets) = Routines.normalize(newItems, newSupersets)
        val validSlotIds = normItems.map { it.itemId }.toSet()
        val keptOverrides = overridesKg.filterKeys { k ->
            val slot = k.substringAfter("::", "")
            slot in validSlotIds
        }
        val legacyPer = normItems
            .groupBy { it.exerciseId }
            .mapNotNull { (exId, list) ->
                if (list.size == 1 && !list.first().settings.isDefault) exId to list.first().settings else null
            }.toMap()
        return copy(
            exerciseIds = normItems.map { it.exerciseId },
            perExercise = legacyPer,
            overridesKg = keptOverrides,
            items = normItems,
            supersets = normSupersets
        )
    }
}

object Routines {
    const val MIN_PERCENT = 30
    const val MAX_PERCENT = 100
    const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    val STEPS = listOf(1, 2, 3, 5)
    val WEEK_OPTIONS = listOf(1, 2, 3, 4, 6, 8)

    fun legacyItemId(index: Int, exerciseId: String): String = "m${index}_$exerciseId"

    /**
     * Enforces structural invariants on [items] and [supersets]:
     * 1. Guarantees unique [RoutineItem.itemId]s free of "::" and "|".
     * 2. Enforces contiguity for every supersetGroupId (non-adjacent segments get split or cleared).
     * 3. Auto-dissolves any superset group with fewer than 2 items.
     * 4. Prunes unused [supersets] entries and clamps rest bounds.
     */
    fun normalize(
        items: List<RoutineItem>,
        supersets: Map<String, SupersetConfig>
    ): Pair<List<RoutineItem>, Map<String, SupersetConfig>> {
        val seenIds = mutableSetOf<String>()
        val uniqueItems = items.mapIndexed { idx, item ->
            val cleanBase = item.itemId.replace("::", "_").replace("|", "_").ifBlank { "i_${idx}_${item.exerciseId}" }
            var id = cleanBase
            var n = 2
            while (!seenIds.add(id)) id = "${cleanBase}_$n".also { n++ }
            item.copy(itemId = id)
        }

        // Split non-contiguous runs of the same supersetGroupId so groups are always contiguous.
        val updated = uniqueItems.toMutableList()
        val seenGroups = mutableSetOf<String>()
        val nextSupersets = supersets.toMutableMap()
        var i = 0
        while (i < updated.size) {
            val g = updated[i].supersetGroupId
            if (g == null) {
                i++
                continue
            }
            val start = i
            while (i < updated.size && updated[i].supersetGroupId == g) i++
            val runLen = i - start
            if (runLen < 2) {
                // Singleton cannot be a superset -> dissolve.
                updated[start] = updated[start].copy(supersetGroupId = null)
            } else if (!seenGroups.add(g)) {
                // Disjoint second segment with same group id -> give it its own group id.
                var newId = "${g}_2"
                var k = 3
                while (newId in seenGroups || newId in nextSupersets) newId = "${g}_${k++}"
                seenGroups.add(newId)
                val baseCfg = nextSupersets[g] ?: SupersetConfig(newId)
                nextSupersets[newId] = baseCfg.copy(id = newId)
                for (j in start until i) updated[j] = updated[j].copy(supersetGroupId = newId)
            } else if (g !in nextSupersets) {
                nextSupersets[g] = SupersetConfig(id = g)
            }
        }

        val usedGroups = updated.mapNotNull { it.supersetGroupId }.toSet()
        val cleanSupersets = usedGroups.associateWith { id ->
            val cfg = nextSupersets[id] ?: SupersetConfig(id)
            cfg.copy(
                id = id,
                transitionRestSeconds = cfg.transitionRestSeconds.coerceIn(
                    SupersetConfig.MIN_TRANSITION_REST,
                    SupersetConfig.MAX_TRANSITION_REST
                ),
                roundRestSeconds = cfg.roundRestSeconds?.coerceIn(0, 600)
            )
        }
        return updated to cleanSupersets
    }

    /** Removes every slot referencing [exerciseId], prunes its overrides, and dissolves <2 supersets. */
    fun pruneExercise(routine: Routine, exerciseId: String): Routine {
        val current = routine.resolvedItems()
        val remaining = current.filterNot { it.exerciseId == exerciseId }
        return routine.withItems(remaining, routine.supersets)
    }

    /**
     * Moves the % to [percent] and every hand-set load by the same ratio, so "increase all
     * weights" really moves everything. Loads stay on the trainer's 0.5 kg steps.
     */
    fun scaleOverrides(overrides: Map<String, Float>, from: Int, to: Int): Map<String, Float> {
        if (from == to || from <= 0) return overrides
        return overrides.mapValues { (_, kg) ->
            LoadCalculator.roundToStep(kg * to / from).coerceIn(LoadCalculator.STEP_KG, LoadCalculator.MAX_KG)
        }
    }

    /** The routine one progression step up (or down for a negative [steps]). */
    fun raise(routine: Routine, steps: Int, now: Long): Routine {
        val to = (routine.percent + steps * routine.stepPercent).coerceIn(MIN_PERCENT, MAX_PERCENT)
        return routine.copy(
            percent = to,
            overridesKg = scaleOverrides(routine.overridesKg, routine.percent, to),
            lastRaisedAt = now
        )
    }

    /**
     * Whether finishing the routine now earns a step up. [setReps] are the reps of every set
     * done in the session; [expectedSets] is how many rep-based sets the routine has.
     * [targets], when given, is each set's own target reps (targets <= 0, e.g. timed sets, pass automatically).
     */
    fun earnsStep(
        routine: Routine,
        now: Long,
        setReps: List<Int>,
        expectedSets: Int,
        targets: List<Int>? = null
    ): Boolean = when (routine.progression) {
        Progression.OFF -> false
        Progression.WEEKS -> now - routine.lastRaisedAt >= routine.everyWeeks * WEEK_MS
        Progression.ALL_REPS -> setReps.size >= max(1, expectedSets) &&
            setReps.indices.all { i ->
                val target = targets?.getOrNull(i) ?: routine.reps
                target <= 0 || setReps[i] >= target
            }
    } && routine.percent < MAX_PERCENT

    /** The mode, sets and reps [exerciseId] really uses in [routine]-like settings. */
    fun modeFor(base: TrainingMode, perExercise: Map<String, ExerciseSettings>, exerciseId: String): TrainingMode =
        perExercise[exerciseId]?.mode ?: base

    fun setsFor(base: Int, perExercise: Map<String, ExerciseSettings>, exerciseId: String): Int =
        perExercise[exerciseId]?.sets ?: base

    fun repsFor(base: Int, perExercise: Map<String, ExerciseSettings>, exerciseId: String): Int =
        perExercise[exerciseId]?.reps ?: base

    fun amrapFor(base: Boolean, perExercise: Map<String, ExerciseSettings>, exerciseId: String): Boolean =
        perExercise[exerciseId]?.amrap ?: base

    fun modeFor(base: TrainingMode, settings: ExerciseSettings): TrainingMode = settings.mode ?: base
    fun setsFor(base: Int, settings: ExerciseSettings): Int = settings.sets ?: base
    fun repsFor(base: Int, settings: ExerciseSettings): Int = settings.reps ?: base
    fun amrapFor(base: Boolean, settings: ExerciseSettings): Boolean = settings.amrap ?: base
    fun durationFor(settings: ExerciseSettings): Int? = settings.durationSeconds

    /** One line on how the routine progresses, for the list and the plan screen. */
    fun describe(routine: Routine): String = when (routine.progression) {
        Progression.OFF -> "Progression off"
        Progression.WEEKS -> "+${routine.stepPercent}% every ${routine.everyWeeks} week" + if (routine.everyWeeks == 1) "" else "s"
        Progression.ALL_REPS -> "+${routine.stepPercent}% after a session with all reps done"
    }

    /**
     * Typed lifter-id remapping for [PersonalData.remap]: parses the JSON array and remaps ONLY
     * keys inside `"overrides"` / `"overridesKg"` maps, never corrupting routine names, notes,
     * fallbackName, itemId, or supersetGroupId.
     */
    fun remapLifters(json: String, moved: Map<String, String>): String {
        if (moved.isEmpty()) return json
        val array = runCatching { Json.parseToJsonElement(json).jsonArray }.getOrNull() ?: return json
        fun remapMap(obj: JsonObject): JsonObject = JsonObject(
            obj.entries.associate { (k, v) ->
                val sep = k.indexOf("::")
                val newKey = if (sep <= 0) k else {
                    val from = k.substring(0, sep)
                    val to = moved[from] ?: from
                    "$to${k.substring(sep)}"
                }
                newKey to v
            }
        )
        return JsonArray(array.map { elem ->
            val obj = elem as? JsonObject ?: return@map elem
            val remapped = obj.entries.associate { (k, v) ->
                if ((k == "overrides" || k == "overridesKg") && v is JsonObject) k to remapMap(v)
                else k to v
            }
            JsonObject(remapped)
        }).toString()
    }

    private fun encodeSettings(x: ExerciseSettings): JsonObject = buildJsonObject {
        x.mode?.let { put("mode", it.name) }
        x.sets?.let { put("sets", it) }
        x.reps?.let { put("reps", it) }
        x.echoLevel?.let { put("echo", it.name) }
        x.eccentricPercent?.let { put("eccentric", it) }
        x.amrap?.let { put("amrap", it) }
        x.durationSeconds?.let { put("duration", it) }
    }

    private fun decodeSettings(x: JsonObject): ExerciseSettings = ExerciseSettings(
        mode = modeNamed(x["mode"]?.jsonPrimitive?.contentOrNull),
        sets = x["sets"]?.jsonPrimitive?.intOrNull,
        reps = x["reps"]?.jsonPrimitive?.intOrNull,
        echoLevel = x["echo"]?.jsonPrimitive?.contentOrNull?.let { n -> EchoLevelChoice.entries.firstOrNull { it.name == n } },
        eccentricPercent = x["eccentric"]?.jsonPrimitive?.intOrNull,
        amrap = x["amrap"]?.jsonPrimitive?.booleanOrNull,
        durationSeconds = x["duration"]?.jsonPrimitive?.intOrNull?.coerceIn(5, 600)
    )

    fun encode(routines: List<Routine>): String = buildJsonArray {
        routines.forEach { raw ->
            val isV2 = raw.items.isNotEmpty() ||
                raw.supersets.isNotEmpty() ||
                raw.exerciseIds.distinct().size != raw.exerciseIds.size ||
                raw.perExercise.values.any { it.durationSeconds != null }
            if (!isV2) {
                add(buildJsonObject {
                    put("id", raw.id)
                    put("name", raw.name)
                    put("exercises", JsonArray(raw.exerciseIds.map(::JsonPrimitive)))
                    put("percent", raw.percent)
                    put("sets", raw.sets)
                    put("reps", raw.reps)
                    put("overrides", JsonObject(raw.overridesKg.mapValues { JsonPrimitive(it.value) }))
                    put("progression", raw.progression.name)
                    put("step", raw.stepPercent)
                    put("weeks", raw.everyWeeks)
                    put("raisedAt", raw.lastRaisedAt)
                    raw.lastDoneAt?.let { put("doneAt", it) }
                    raw.note?.let { put("note", it) }
                    put("mode", raw.mode.name)
                    put("amrap", raw.amrap)
                    raw.raisedFrom?.let { put("raisedFrom", it) }
                    put("perExercise", JsonObject(raw.perExercise.mapValues { (_, x) -> encodeSettings(x) }))
                })
                return@forEach
            }
            val items = raw.resolvedItems()
            val (normItems, normSupersets) = normalize(items, raw.supersets)
            val overrides = if (raw.items.isNotEmpty()) raw.overridesKg else migrateLegacyOverrides(raw.overridesKg, normItems)
            add(buildJsonObject {
                put("schema", 2)
                put("id", raw.id)
                put("name", raw.name)
                put("exercises", JsonArray(normItems.map { JsonPrimitive(it.exerciseId) }))
                put("items", buildJsonArray {
                    normItems.forEach { item ->
                        add(buildJsonObject {
                            put("itemId", item.itemId)
                            put("exerciseId", item.exerciseId)
                            if (item.fallbackName.isNotBlank()) put("fallbackName", item.fallbackName)
                            item.supersetGroupId?.let { put("supersetGroupId", it) }
                            if (!item.settings.isDefault) put("settings", encodeSettings(item.settings))
                        })
                    }
                })
                if (normSupersets.isNotEmpty()) {
                    put("supersets", buildJsonObject {
                        normSupersets.forEach { (id, cfg) ->
                            put(id, buildJsonObject {
                                put("transitionRest", cfg.transitionRestSeconds)
                                cfg.roundRestSeconds?.let { put("roundRest", it) }
                            })
                        }
                    })
                }
                put("percent", raw.percent)
                put("sets", raw.sets)
                put("reps", raw.reps)
                put("overrides", JsonObject(overrides.mapValues { JsonPrimitive(it.value) }))
                put("progression", raw.progression.name)
                put("step", raw.stepPercent)
                put("weeks", raw.everyWeeks)
                put("raisedAt", raw.lastRaisedAt)
                raw.lastDoneAt?.let { put("doneAt", it) }
                raw.note?.let { put("note", it) }
                put("mode", raw.mode.name)
                put("amrap", raw.amrap)
                raw.raisedFrom?.let { put("raisedFrom", it) }
                val legacyPer = normItems.groupBy { it.exerciseId }
                    .mapNotNull { (exId, list) -> if (list.size == 1 && !list.first().settings.isDefault) exId to list.first().settings else null }
                    .toMap()
                put("perExercise", JsonObject(legacyPer.mapValues { (_, x) -> encodeSettings(x) }))
            })
        }
    }.toString()

    private fun migrateLegacyOverrides(overrides: Map<String, Float>, items: List<RoutineItem>): Map<String, Float> {
        val byEx = items.groupBy { it.exerciseId }
        val out = mutableMapOf<String, Float>()
        overrides.forEach { (k, v) ->
            val sep = k.indexOf("::")
            if (sep <= 0) return@forEach
            val lifter = k.substring(0, sep)
            val target = k.substring(sep + 2)
            // Already matches an itemId directly?
            if (items.any { it.itemId == target }) {
                out[k] = v
            } else {
                // Legacy exerciseId key -> apply to matching synthesized slot(s).
                byEx[target]?.forEach { item -> out["$lifter::${item.itemId}"] = v }
            }
        }
        return out
    }

    /** Reads both v2 ("items") and legacy v1 ("exercises" + "perExercise") JSON losslessly. */
    fun decode(json: String?): List<Routine> {
        if (json.isNullOrBlank()) return emptyList()
        val array = runCatching { Json.parseToJsonElement(json).jsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { e ->
            runCatching {
                val o = e.jsonObject
                fun str(k: String) = o[k]?.jsonPrimitive?.contentOrNull
                val rawOverrides = o["overrides"]?.jsonObject?.mapValues { it.value.jsonPrimitive.float }.orEmpty()
                val legacyPer = o["perExercise"]?.jsonObject?.mapValues { (_, v) -> decodeSettings(v.jsonObject) }.orEmpty()
                val rawItemsElem = o["items"]?.jsonArray
                val rawSupersets = o["supersets"]?.jsonObject?.mapNotNull { (id, v) ->
                    runCatching {
                        val s = v.jsonObject
                        id to SupersetConfig(
                            id = id,
                            transitionRestSeconds = s["transitionRest"]?.jsonPrimitive?.intOrNull ?: SupersetConfig.DEFAULT_TRANSITION_REST,
                            roundRestSeconds = s["roundRest"]?.jsonPrimitive?.intOrNull
                        )
                    }.getOrNull()
                }?.toMap().orEmpty()

                val normItems: List<RoutineItem>
                val normSupersets: Map<String, SupersetConfig>
                val finalExerciseIds: List<String>
                val finalOverrides: Map<String, Float>
                if (rawItemsElem != null) {
                    val parsedItems = rawItemsElem.mapIndexedNotNull { idx, elem ->
                        runCatching {
                            val itObj = elem.jsonObject
                            val exId = itObj["exerciseId"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                            val itemId = itObj["itemId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                                ?: legacyItemId(idx, exId)
                            RoutineItem(
                                itemId = itemId,
                                exerciseId = exId,
                                fallbackName = itObj["fallbackName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                settings = itObj["settings"]?.jsonObject?.let(::decodeSettings) ?: ExerciseSettings(),
                                supersetGroupId = itObj["supersetGroupId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                            )
                        }.getOrNull()
                    }
                    val normalized = normalize(parsedItems, rawSupersets)
                    normItems = normalized.first
                    normSupersets = normalized.second
                    finalExerciseIds = normItems.map { it.exerciseId }
                    finalOverrides = migrateLegacyOverrides(rawOverrides, normItems)
                } else {
                    normItems = emptyList()
                    normSupersets = emptyMap()
                    finalExerciseIds = o["exercises"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                    finalOverrides = rawOverrides
                }

                Routine(
                    id = str("id")!!,
                    name = str("name").orEmpty(),
                    exerciseIds = finalExerciseIds,
                    percent = o["percent"]?.jsonPrimitive?.int ?: 60,
                    sets = o["sets"]?.jsonPrimitive?.int ?: 3,
                    reps = o["reps"]?.jsonPrimitive?.int ?: 10,
                    overridesKg = finalOverrides,
                    progression = str("progression")?.let { p -> Progression.entries.firstOrNull { it.name == p } } ?: Progression.OFF,
                    stepPercent = o["step"]?.jsonPrimitive?.int ?: 2,
                    everyWeeks = o["weeks"]?.jsonPrimitive?.int ?: 2,
                    lastRaisedAt = o["raisedAt"]?.jsonPrimitive?.long ?: 0L,
                    lastDoneAt = o["doneAt"]?.jsonPrimitive?.long,
                    note = str("note"),
                    mode = modeNamed(str("mode")) ?: TrainingMode.OLD_SCHOOL,
                    perExercise = legacyPer,
                    amrap = o["amrap"]?.jsonPrimitive?.booleanOrNull ?: false,
                    raisedFrom = o["raisedFrom"]?.jsonPrimitive?.intOrNull,
                    items = normItems,
                    supersets = normSupersets
                )
            }.getOrNull()
        }
    }

    private fun modeNamed(name: String?): TrainingMode? = TrainingMode.entries.firstOrNull { it.name == name }
}
