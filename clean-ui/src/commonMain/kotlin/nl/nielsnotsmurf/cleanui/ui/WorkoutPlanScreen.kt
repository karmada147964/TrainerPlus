package nl.nielsnotsmurf.cleanui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nl.nielsnotsmurf.cleanui.logic.ExerciseSearch
import nl.nielsnotsmurf.cleanui.logic.ExerciseSettings
import nl.nielsnotsmurf.cleanui.logic.LoadCalculator
import nl.nielsnotsmurf.cleanui.logic.Progression
import nl.nielsnotsmurf.cleanui.logic.Routine
import nl.nielsnotsmurf.cleanui.logic.RoutineItem
import nl.nielsnotsmurf.cleanui.logic.Routines
import nl.nielsnotsmurf.cleanui.logic.SupersetConfig
import nl.nielsnotsmurf.cleanui.logic.WorkoutBuilder
import nl.nielsnotsmurf.cleanui.model.EchoLevelChoice
import nl.nielsnotsmurf.cleanui.model.TrainingMode
import nl.nielsnotsmurf.cleanui.sound.clickSounds
import nl.nielsnotsmurf.cleanui.theme.CleanColors
import nl.nielsnotsmurf.cleanui.ui.components.CleanFilterChip
import nl.nielsnotsmurf.cleanui.ui.components.GhostButton
import nl.nielsnotsmurf.cleanui.ui.components.InfoButton
import nl.nielsnotsmurf.cleanui.ui.components.LoadText
import nl.nielsnotsmurf.cleanui.ui.components.PrimaryButton
import nl.nielsnotsmurf.cleanui.ui.components.SectionLabel
import nl.nielsnotsmurf.cleanui.ui.components.Stepper
import nl.nielsnotsmurf.cleanui.ui.components.Tag
import nl.nielsnotsmurf.cleanui.ui.components.cables

private sealed interface PlanBlock {
    data class Single(val item: BuiltItem, val index: Int) : PlanBlock
    data class Superset(val groupId: String, val items: List<Pair<BuiltItem, Int>>) : PlanBlock
}

/**
 * The built workout or an opened routine, with per-slot identity (allowing duplicate exercises),
 * bodyweight support, and contiguous superset grouping.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkoutPlanScreen(
    state: CleanUiState,
    workout: BuiltWorkout,
    /** The saved routine behind [workout], or null for a freshly built workout. */
    routine: Routine?,
    loadFor: (lifterId: String, item: BuiltItem) -> Float,
    onPercent: (Int) -> Unit,
    onSubstitute: (itemId: String) -> Unit,
    onRemove: (itemId: String) -> Unit,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onSets: (Int) -> Unit,
    onReps: (Int) -> Unit,
    onNudgeLoad: (lifterId: String, itemId: String, steps: Int) -> Unit,
    onAdd: () -> Unit,
    onSaveAsRoutine: (String) -> Unit,
    onRename: (String) -> Unit,
    onProgression: (Progression, step: Int, weeks: Int) -> Unit,
    onMode: (TrainingMode) -> Unit = {},
    onAmrap: (Boolean) -> Unit = {},
    onExerciseSettings: (itemId: String, ExerciseSettings) -> Unit = { _, _ -> },
    onMove: (itemId: String, delta: Int) -> Unit = { _, _ -> },
    onGroupByEquipment: () -> Unit = {},
    onLinkSuperset: (itemIdA: String, itemIdB: String) -> Unit = { _, _ -> },
    onUnlinkSuperset: (itemId: String) -> Unit = {},
    onUngroupSuperset: (groupId: String) -> Unit = {},
    onSupersetConfig: (groupId: String, transitionRest: Int, roundRest: Int?) -> Unit = { _, _, _ -> }
) {
    val lifters = state.activeLifters
    var naming by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<BuiltItem?>(null) }
    var editingSupersetId by remember { mutableStateOf<String?>(null) }

    editingItem?.let { item ->
        ExerciseSettingsDialog(
            item = item,
            workout = workout,
            onDismiss = { editingItem = null },
            onDone = { onExerciseSettings(item.itemId, it); editingItem = null }
        )
    }
    editingSupersetId?.let { groupId ->
        val cfg = workout.supersets[groupId] ?: SupersetConfig(groupId)
        SupersetRestDialog(
            config = cfg,
            onDismiss = { editingSupersetId = null },
            onDone = { trans, round -> onSupersetConfig(groupId, trans, round); editingSupersetId = null }
        )
    }
    if (naming) {
        NameDialog(
            title = if (routine == null) "Save as routine" else "Rename routine",
            initial = workout.title,
            onDismiss = { naming = false },
            onDone = { name -> if (routine == null) onSaveAsRoutine(name) else onRename(name); naming = false }
        )
    }

    val avgSets = if (workout.items.isEmpty()) workout.sets else (workout.totalSets + workout.items.size / 2) / workout.items.size
    val minutes = WorkoutBuilder.estimatedMinutes(workout.items.size, lifters.size, avgSets)
    val switches = WorkoutBuilder.equipmentSwitches(workout.exercises)

    val canGroupByEquipment = remember(workout.items) {
        val byEx = workout.items.associate { it.exercise.id to it.exercise }
        val current = workout.items.map { RoutineItem(it.itemId, it.exercise.id, it.exercise.name, it.settings, it.supersetGroupId) }
        WorkoutBuilder.orderBlocksByEquipment(current, byEx).map { it.itemId } != current.map { it.itemId }
    }

    // Track duplicate occurrence badges ("#1", "#2") when the same exercise appears more than once.
    val duplicateNumbers = remember(workout.items) {
        val counts = workout.items.groupingBy { it.exercise.id }.eachCount()
        val seen = mutableMapOf<String, Int>()
        workout.items.associate { item ->
            val total = counts[item.exercise.id] ?: 1
            if (total > 1) {
                val n = (seen[item.exercise.id] ?: 0) + 1
                seen[item.exercise.id] = n
                item.itemId to n
            } else {
                item.itemId to null
            }
        }
    }

    val blocks = remember(workout.items) {
        val out = mutableListOf<PlanBlock>()
        var i = 0
        while (i < workout.items.size) {
            val g = workout.items[i].supersetGroupId
            if (g == null) {
                out += PlanBlock.Single(workout.items[i], i)
                i++
            } else {
                val grouped = mutableListOf<Pair<BuiltItem, Int>>()
                while (i < workout.items.size && workout.items[i].supersetGroupId == g) {
                    grouped += workout.items[i] to i
                    i++
                }
                if (grouped.size >= 2) out += PlanBlock.Superset(g, grouped)
                else out += PlanBlock.Single(grouped.first().first, grouped.first().second)
            }
        }
        out
    }

    val hasMissing = workout.items.any { it.isMissing }
    val allBodyweight = workout.items.isNotEmpty() && workout.items.all { it.exercise.isBodyweight }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 20.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text(
                workout.title.ifBlank { "New routine" },
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            InfoButton(
                title = "How this workout works",
                text = "Mode, sets, reps and % are the base for every exercise. Tap Edit on any slot to give it its own settings.\n\n" +
                    "Tap Link ↓ to pair adjacent exercises into a superset that alternates set by set (A1 → B1 → rest → A2 → B2). " +
                    "You can add the same exercise more than once, and mix bodyweight and cable moves.\n\n" +
                    "Tap − or + next to a load to change it; a new % moves those loads too." +
                    if (routine != null) "\n\nChanges are saved in the routine." else ""
            )
            if (routine != null) TextButton(onClick = { naming = true }) { Text("Rename", color = CleanColors.Accent) }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val supersetCount = workout.supersets.size
            Text(
                buildString {
                    append("${workout.items.size} exercise${if (workout.items.size == 1) "" else "s"}")
                    if (supersetCount > 0) append(" · $supersetCount superset${if (supersetCount == 1) "" else "s"}")
                    append(" · about $minutes min · ")
                    append(
                        if (switches == 0) "no equipment changes"
                        else "$switches equipment change" + if (switches == 1) "" else "s"
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                color = CleanColors.Muted
            )
            if (!allBodyweight) {
                SectionLabel("Training mode")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TrainingMode.entries.forEach { m ->
                        CleanFilterChip(m.label, selected = workout.mode == m, onClick = { onMode(m) })
                    }
                    CleanFilterChip("AMRAP", selected = workout.amrap, onClick = { onAmrap(!workout.amrap) })
                }
                if (workout.amrap) Text(AMRAP_HINT, style = MaterialTheme.typography.bodySmall, color = CleanColors.Muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stepper("Sets", workout.sets.toString(), onMinus = { onSets(workout.sets - 1) }, onPlus = { onSets(workout.sets + 1) }, Modifier.weight(1f))
                Stepper("Reps", workout.reps.toString(), onMinus = { onReps(workout.reps - 1) }, onPlus = { onReps(workout.reps + 1) }, Modifier.weight(1f))
            }
            if (!allBodyweight) {
                Stepper(
                    "Load for every cable exercise, % of 1RM",
                    "${workout.percent}%",
                    onMinus = { onPercent(workout.percent - 1) },
                    onPlus = { onPercent(workout.percent + 1) }
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LoadCalculator.PERCENT_PRESETS.forEach { p ->
                        CleanFilterChip("$p%", selected = workout.percent == p, onClick = { onPercent(p) })
                    }
                }
            }

            if (canGroupByEquipment) {
                GhostButton("Group by equipment", onClick = onGroupByEquipment)
            }

            var lastEquipment: String? = null
            blocks.forEach { block ->
                when (block) {
                    is PlanBlock.Single -> {
                        val item = block.item
                        val idx = block.index
                        val equipment = item.exercise.equipment.ifBlank { "Other" }
                        if (!equipment.equals(lastEquipment, ignoreCase = true)) {
                            Spacer(Modifier.height(4.dp))
                            SectionLabel(ExerciseSearch.equipmentLabels(equipment))
                            lastEquipment = equipment
                        }
                        val nextItem = workout.items.getOrNull(idx + 1)
                        PlanRow(
                            item = item,
                            duplicateNum = duplicateNumbers[item.itemId],
                            workout = workout,
                            state = state,
                            lifters = lifters,
                            loadFor = loadFor,
                            onSubstitute = { onSubstitute(item.itemId) },
                            onRemove = { onRemove(item.itemId) },
                            onNudgeLoad = { lId, steps -> onNudgeLoad(lId, item.itemId, steps) },
                            canMoveUp = idx > 0,
                            canMoveDown = idx < workout.items.lastIndex,
                            onMove = { d -> onMove(item.itemId, d) },
                            onEdit = { editingItem = item },
                            onLinkDown = if (nextItem != null) ({ onLinkSuperset(item.itemId, nextItem.itemId) }) else null,
                            onUnlink = null,
                            showDivider = true
                        )
                    }
                    is PlanBlock.Superset -> {
                        lastEquipment = null
                        val cfg = workout.supersets[block.groupId] ?: SupersetConfig(block.groupId)
                        val shape = RoundedCornerShape(16.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(CleanColors.Surface.copy(alpha = 0.55f))
                                .border(1.5.dp, CleanColors.Accent.copy(alpha = 0.45f), shape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    "SUPERSET · ${block.items.size} exercises",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CleanColors.AccentInk,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { editingSupersetId = block.groupId }) {
                                    Text(
                                        "Rest: ${cfg.transitionRestSeconds}s / ${cfg.roundRestSeconds?.let { "${it}s" } ?: "std"}",
                                        color = CleanColors.Accent
                                    )
                                }
                                TextButton(onClick = { onUngroupSuperset(block.groupId) }) {
                                    Text("Ungroup", color = CleanColors.Muted)
                                }
                            }
                            block.items.forEachIndexed { localIdx, (item, globalIdx) ->
                                val isLastInGroup = localIdx == block.items.lastIndex
                                val nextAfterGroup = if (isLastInGroup) workout.items.getOrNull(globalIdx + 1) else null
                                PlanRow(
                                    item = item,
                                    duplicateNum = duplicateNumbers[item.itemId],
                                    workout = workout,
                                    state = state,
                                    lifters = lifters,
                                    loadFor = loadFor,
                                    onSubstitute = { onSubstitute(item.itemId) },
                                    onRemove = { onRemove(item.itemId) },
                                    onNudgeLoad = { lId, steps -> onNudgeLoad(lId, item.itemId, steps) },
                                    canMoveUp = globalIdx > 0,
                                    canMoveDown = globalIdx < workout.items.lastIndex,
                                    onMove = { d -> onMove(item.itemId, d) },
                                    onEdit = { editingItem = item },
                                    onLinkDown = if (nextAfterGroup != null) ({ onLinkSuperset(item.itemId, nextAfterGroup.itemId) }) else null,
                                    onUnlink = { onUnlinkSuperset(item.itemId) },
                                    showDivider = !isLastInGroup
                                )
                            }
                        }
                    }
                }
            }

            if (workout.items.isEmpty()) {
                Text("No exercises yet. Add them from the library.", style = MaterialTheme.typography.bodyMedium)
            }
            GhostButton("Add exercise", onClick = onAdd)

            if (routine != null && !allBodyweight) ProgressionCard(routine, onProgression)

            if (hasMissing) {
                Text(
                    "One or more deleted custom exercises must be swapped or removed before starting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CleanColors.Danger
                )
            }
            workout.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = CleanColors.Danger) }
            Spacer(Modifier.height(4.dp))
            PrimaryButton(
                text = "Start workout",
                onClick = onStart,
                enabled = workout.items.isNotEmpty() && !hasMissing,
                loading = workout.isStarting,
                accent = true
            )
            if (routine == null && workout.items.isNotEmpty()) GhostButton("Save as routine", onClick = { naming = true })
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PlanRow(
    item: BuiltItem,
    duplicateNum: Int?,
    workout: BuiltWorkout,
    state: CleanUiState,
    lifters: List<UiLifter>,
    loadFor: (String, BuiltItem) -> Float,
    onSubstitute: () -> Unit,
    onRemove: () -> Unit,
    onNudgeLoad: (String, Int) -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMove: (Int) -> Unit,
    onEdit: () -> Unit,
    onLinkDown: (() -> Unit)?,
    onUnlink: (() -> Unit)?,
    showDivider: Boolean
) {
    val ex = item.exercise
    val bw = ex.isBodyweight
    val mode = workout.modeFor(item)
    val duration = workout.durationFor(item)
    val amrap = workout.amrapFor(item)
    val custom = !item.settings.isDefault
    val title = if (duplicateNum != null) "${ex.name} #$duplicateNum" else ex.name

    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (item.isMissing) CleanColors.Danger else CleanColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.isMissing) {
                    Text(
                        "Deleted custom exercise · swap or remove",
                        style = MaterialTheme.typography.bodySmall,
                        color = CleanColors.Danger
                    )
                } else {
                    Text(
                        listOf(ex.region, ExerciseSearch.muscleLabel(ex.muscleGroup)).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = CleanColors.Muted,
                        maxLines = 1
                    )
                    val repPart = when {
                        duration != null -> "${duration}s"
                        amrap -> "AMRAP"
                        else -> workout.repsFor(item).toString()
                    }
                    val detail = if (bw) {
                        "${workout.setsFor(item)}×$repPart · Bodyweight"
                    } else {
                        "${workout.setsFor(item)}×$repPart · ${mode.label}" +
                            if (mode == TrainingMode.ECHO) {
                                " ${(item.settings.echoLevel ?: EchoLevelChoice.HARDER).label} · ecc. ${item.settings.eccentricPercent ?: 100}%"
                            } else ""
                    }
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (custom) CleanColors.Accent else CleanColors.Muted,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                item.isMissing -> Tag("Missing")
                bw -> Tag("Bodyweight")
                mode == TrainingMode.ECHO -> Text("Load adapts", style = MaterialTheme.typography.bodySmall, color = CleanColors.Muted)
                else -> Column(horizontalAlignment = Alignment.End) {
                    lifters.forEach { l ->
                        val orm = state.oneRepMax(l.id, ex.id)
                        val prefix = if (orm == null || orm.isEstimate) "~" else ""
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onNudgeLoad(l.id, -1) }) { Text("−", color = CleanColors.Ink) }
                            LoadText(prefix + LoadCalculator.format(loadFor(l.id, item), state.unit), ex.cables, color = l.color)
                            TextButton(onClick = { onNudgeLoad(l.id, 1) }) { Text("+", color = CleanColors.Ink) }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!item.isMissing) TextButton(onClick = onEdit) { Text("Edit", color = CleanColors.Accent) }
            TextButton(onClick = onSubstitute) { Text("Swap", color = CleanColors.Accent) }
            if (onLinkDown != null) TextButton(onClick = onLinkDown) { Text("Link ↓", color = CleanColors.Accent) }
            if (onUnlink != null) TextButton(onClick = onUnlink) { Text("Unlink", color = CleanColors.Muted) }
            TextButton(onClick = onRemove) { Text("Remove", color = CleanColors.Muted) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { onMove(-1) }, enabled = canMoveUp) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up", tint = if (canMoveUp) CleanColors.Ink else CleanColors.Line)
            }
            IconButton(onClick = { onMove(1) }, enabled = canMoveDown) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down", tint = if (canMoveDown) CleanColors.Ink else CleanColors.Line)
            }
        }
        if (showDivider) Box(Modifier.fillMaxWidth().height(1.dp).background(CleanColors.Line))
    }
}

/** How a routine goes up by itself; applied each time the routine is finished. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressionCard(routine: Routine, onProgression: (Progression, Int, Int) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(CleanColors.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionLabel("Progression")
        Text(
            "Raises the % of 1RM for every cable exercise when you finish this routine. Loads keep following each lifter's 1RM, " +
                "so a new 1RM test moves them as well.",
            style = MaterialTheme.typography.bodySmall,
            color = CleanColors.Muted
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CleanFilterChip("Off", routine.progression == Progression.OFF) { onProgression(Progression.OFF, routine.stepPercent, routine.everyWeeks) }
            CleanFilterChip("Every few weeks", routine.progression == Progression.WEEKS) { onProgression(Progression.WEEKS, routine.stepPercent, routine.everyWeeks) }
            CleanFilterChip("When all reps are done", routine.progression == Progression.ALL_REPS) { onProgression(Progression.ALL_REPS, routine.stepPercent, routine.everyWeeks) }
        }
        if (routine.progression != Progression.OFF) {
            SectionLabel("Step")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Routines.STEPS.forEach { st ->
                    CleanFilterChip("+$st%", routine.stepPercent == st) { onProgression(routine.progression, st, routine.everyWeeks) }
                }
            }
        }
        if (routine.progression == Progression.WEEKS) {
            SectionLabel("Every")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Routines.WEEK_OPTIONS.forEach { wk ->
                    CleanFilterChip("$wk wk", routine.everyWeeks == wk) { onProgression(routine.progression, routine.stepPercent, wk) }
                }
            }
        }
        Text(Routines.describe(routine), style = MaterialTheme.typography.bodyMedium)
        routine.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CleanColors.Accent) }
    }
}

/** One slot's own mode, sets, reps, or timed duration; "Same as routine" follows the routine again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExerciseSettingsDialog(
    item: BuiltItem,
    workout: BuiltWorkout,
    onDismiss: () -> Unit,
    onDone: (ExerciseSettings) -> Unit
) {
    val exercise = item.exercise
    val bw = exercise.isBodyweight
    var mode by remember(item) { mutableStateOf(workout.modeFor(item)) }
    var sets by remember(item) { mutableStateOf(workout.setsFor(item)) }
    var reps by remember(item) { mutableStateOf(workout.repsFor(item)) }
    var duration by remember(item) { mutableStateOf(workout.durationFor(item)) }
    var echo by remember(item) { mutableStateOf(item.settings.echoLevel ?: EchoLevelChoice.HARDER) }
    var eccentric by remember(item) { mutableStateOf(item.settings.eccentricPercent ?: 100) }
    var amrap by remember(item) { mutableStateOf(workout.amrapFor(item)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.clickSounds(),
        containerColor = CleanColors.Background,
        title = { Text(exercise.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (bw) {
                    SectionLabel("Tracking mode")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CleanFilterChip("Count reps", selected = duration == null, onClick = { duration = null })
                        CleanFilterChip("Timed", selected = duration != null, onClick = { duration = duration ?: 30 })
                    }
                    if (duration == null) {
                        CleanFilterChip("AMRAP", selected = amrap, onClick = { amrap = !amrap })
                    }
                } else {
                    SectionLabel("Training mode")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TrainingMode.entries.forEach { m -> CleanFilterChip(m.label, selected = mode == m, onClick = { mode = m }) }
                        CleanFilterChip("AMRAP", selected = amrap && duration == null, onClick = { duration = null; amrap = !amrap })
                    }
                    if (mode == TrainingMode.ECHO) {
                        SectionLabel("Echo level")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            EchoLevelChoice.entries.forEach { l -> CleanFilterChip(l.label, selected = echo == l, onClick = { echo = l }) }
                        }
                        Stepper(
                            "Eccentric (on the way down)", "$eccentric%",
                            onMinus = { eccentric = (eccentric - 10).coerceAtLeast(0) },
                            onPlus = { eccentric = (eccentric + 10).coerceAtMost(150) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Stepper("Sets", sets.toString(), onMinus = { sets = (sets - 1).coerceAtLeast(1) }, onPlus = { sets = (sets + 1).coerceAtMost(10) }, Modifier.weight(1f))
                    if (duration != null) {
                        Stepper(
                            "Seconds", "${duration}s",
                            onMinus = { duration = ((duration ?: 30) - 5).coerceAtLeast(5) },
                            onPlus = { duration = ((duration ?: 30) + 5).coerceAtMost(300) },
                            Modifier.weight(1f)
                        )
                    } else {
                        Stepper("Reps", reps.toString(), onMinus = { reps = (reps - 1).coerceAtLeast(1) }, onPlus = { reps = (reps + 1).coerceAtMost(50) }, Modifier.weight(1f))
                    }
                }
                TextButton(onClick = {
                    mode = workout.mode
                    sets = workout.sets
                    reps = workout.reps
                    amrap = workout.amrap
                    echo = EchoLevelChoice.HARDER
                    eccentric = 100
                    duration = null
                }) {
                    Text(
                        if (bw) "Same as routine (${workout.sets}×${workout.reps})"
                        else "Same as routine (${workout.sets}×${if (workout.amrap) "AMRAP" else workout.reps} · ${workout.mode.label})",
                        color = CleanColors.Muted
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onDone(
                    ExerciseSettings(
                        mode = if (bw) null else mode,
                        sets = sets,
                        reps = reps,
                        echoLevel = echo.takeIf { !bw && mode == TrainingMode.ECHO },
                        eccentricPercent = eccentric.takeIf { !bw && mode == TrainingMode.ECHO },
                        amrap = if (duration != null) null else amrap,
                        durationSeconds = duration
                    )
                )
            }) { Text("Save", color = CleanColors.Ink) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Configures intra-round transition rest (0..60s) and post-round rest (default or 0..600s) for a superset. */
@Composable
private fun SupersetRestDialog(
    config: SupersetConfig,
    onDismiss: () -> Unit,
    onDone: (transitionRest: Int, roundRest: Int?) -> Unit
) {
    var transition by remember(config) { mutableStateOf(config.transitionRestSeconds) }
    var roundRest by remember(config) { mutableStateOf(config.roundRestSeconds) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.clickSounds(),
        containerColor = CleanColors.Background,
        title = { Text("Superset rest") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Stepper(
                    "Switch rest (between exercises)",
                    if (transition == 0) "0s (none)" else "${transition}s",
                    onMinus = { transition = (transition - 5).coerceAtLeast(SupersetConfig.MIN_TRANSITION_REST) },
                    onPlus = { transition = (transition + 5).coerceAtMost(SupersetConfig.MAX_TRANSITION_REST) }
                )
                SectionLabel("Rest after full round")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CleanFilterChip("Default rest", selected = roundRest == null, onClick = { roundRest = null })
                    CleanFilterChip("Custom", selected = roundRest != null, onClick = { roundRest = roundRest ?: 90 })
                }
                roundRest?.let { sec ->
                    Stepper(
                        "Round rest",
                        "${sec}s",
                        onMinus = { roundRest = (sec - 15).coerceAtLeast(0) },
                        onPlus = { roundRest = (sec + 15).coerceAtMost(600) }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDone(transition, roundRest) }) { Text("Save", color = CleanColors.Ink) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Asks for a routine name. */
@Composable
internal fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.clickSounds(),
        containerColor = CleanColors.Background,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                placeholder = { Text("Name") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = CleanColors.Ink)
            )
        },
        confirmButton = {
            TextButton(onClick = { onDone(name) }, enabled = name.isNotBlank()) { Text("Save", color = CleanColors.Ink) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
