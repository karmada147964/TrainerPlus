package nl.nielsnotsmurf.cleanui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import nl.nielsnotsmurf.cleanui.logic.CustomExercise
import nl.nielsnotsmurf.cleanui.logic.ExerciseSearch
import nl.nielsnotsmurf.cleanui.logic.Routine
import nl.nielsnotsmurf.cleanui.model.ExerciseCard
import nl.nielsnotsmurf.cleanui.theme.CleanColors
import nl.nielsnotsmurf.cleanui.ui.components.CleanFilterChip
import nl.nielsnotsmurf.cleanui.ui.components.ExerciseRow
import nl.nielsnotsmurf.cleanui.ui.tour.TourTargets
import nl.nielsnotsmurf.cleanui.ui.tour.tourTarget

private const val ALL = "All"
private const val FAVOURITES = "Favourites"
private const val CUSTOM = "Custom"

@Composable
fun ExercisesScreen(
    state: CleanUiState,
    /** Null when shown as a tab. */
    onBack: (() -> Unit)?,
    onOpenExercise: (ExerciseCard) -> Unit,
    onRowShown: (ExerciseCard) -> Unit,
    onToggleFavorite: (ExerciseCard) -> Unit,
    /** Only show exercises for this body region (from the Muscle groups screen). */
    region: String? = null,
    onAddCustom: ((
        name: String,
        isBodyweight: Boolean,
        region: String,
        muscleGroup: String,
        equipment: List<String>,
        cableConfig: String,
        onCreated: ((ExerciseCard) -> Unit)?
    ) -> String?)? = null,
    onUpdateCustom: ((CustomExercise) -> String?)? = null,
    onDeleteCustom: ((String) -> Unit)? = null,
    routinesUsing: ((String) -> List<Routine>)? = null,
    /** When true (e.g. picking an exercise to add to a routine), newly created custom exercises open/add immediately. */
    selectOnCreate: Boolean = false
) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf(ALL) }
    var equipment by rememberSaveable { mutableStateOf(ALL) }
    var creatingCustom by remember { mutableStateOf(false) }
    var editingCustom by remember { mutableStateOf<CustomExercise?>(null) }

    val pool = remember(state.exercises, region) {
        if (region == null) state.exercises else state.exercises.filter { it.region == region }
    }
    // Body regions first, then every muscle in the library (Forearms, Glutes, …).
    val groups = remember(pool) {
        val regions = BODY_REGIONS.filter { r -> pool.any { it.region == r } }
        val muscles = pool.flatMap { it.muscles }.groupingBy { it }.eachCount()
            .filterKeys { it.isNotBlank() && it !in regions }
            .entries.sortedByDescending { it.value }
            .map { it.key }
        val base = if (pool.any { it.isCustom }) listOf(ALL, FAVOURITES, CUSTOM) else listOf(ALL, FAVOURITES)
        base + regions + muscles
    }
    LaunchedEffect(groups) {
        if (group !in groups) group = ALL
    }
    // Equipment names can be lists ("Bar, Handles"); each part is its own filter.
    val equipmentOptions = remember(pool) {
        listOf(ALL) + pool.flatMap { equipmentParts(it.equipment) }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
    }
    val active = state.activeLifters.map { it.id }.toSet()

    val visible = remember(pool, query, group, equipment, state.oneRepMaxes, active) {
        val q = query.trim().lowercase()
        pool
            .asSequence()
            .filter {
                group == ALL ||
                    (group == FAVOURITES && it.isFavorite) ||
                    (group == CUSTOM && it.isCustom) ||
                    it.region == group ||
                    group in it.muscles
            }
            .filter { equipment == ALL || equipment in equipmentParts(it.equipment) }
            .filter { q.isEmpty() || ExerciseSearch.matches(it, q) }
            // Things you've done (or have a 1RM for) first, then favourites, then custom, then popularity.
            .sortedWith(
                compareByDescending<ExerciseCard> { ex -> active.count { state.oneRepMax(it, ex.id)?.isEstimate == false } }
                    .thenByDescending { it.isFavorite }
                    .thenByDescending { it.lastPerformedAt ?: 0L }
                    .thenByDescending { it.isCustom }
                    .thenByDescending { it.popularity }
            )
            .toList()
    }

    if (creatingCustom && onAddCustom != null) {
        CustomExerciseDialog(
            initial = null,
            affectedRoutines = emptyList(),
            onDismiss = { creatingCustom = false },
            onSave = { name, isBodyweight, reg, muscle, eq, cable ->
                onAddCustom(
                    name, isBodyweight, reg, muscle, eq, cable,
                    if (selectOnCreate) ({ created -> onOpenExercise(created) }) else null
                )
            }
        )
    }

    editingCustom?.let { custom ->
        if (onUpdateCustom != null) {
            CustomExerciseDialog(
                initial = custom,
                affectedRoutines = routinesUsing?.invoke(custom.id).orEmpty(),
                onDismiss = { editingCustom = null },
                onSave = { name, isBodyweight, reg, muscle, eq, cable ->
                    onUpdateCustom(
                        custom.copy(
                            name = name,
                            isBodyweight = isBodyweight,
                            region = reg,
                            muscleGroup = muscle,
                            equipment = eq,
                            cableConfig = cable
                        )
                    )
                },
                onDelete = onDeleteCustom?.let { del -> { del(custom.id); editingCustom = null } }
            )
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = if (onBack != null) 4.dp else 20.dp, end = 20.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            }
            Text(region ?: "Exercises", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
            if (onAddCustom != null) {
                val shape = RoundedCornerShape(50)
                Text(
                    "+ Custom",
                    style = MaterialTheme.typography.labelMedium,
                    color = CleanColors.AccentInk,
                    modifier = Modifier
                        .clip(shape)
                        .background(CleanColors.AccentSoft)
                        .border(1.dp, CleanColors.Accent, shape)
                        .clickable(role = Role.Button) { creatingCustom = true }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                )
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).tourTarget(TourTargets.SEARCH),
            placeholder = { Text("Search ${pool.size} exercises, e.g. forearms") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = CleanColors.Surface,
                focusedContainerColor = CleanColors.Surface,
                unfocusedBorderColor = CleanColors.Surface,
                focusedBorderColor = CleanColors.Ink
            )
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(groups) { g ->
                Box(if (g == FAVOURITES) Modifier.tourTarget(TourTargets.FAVOURITES) else Modifier) {
                    CleanFilterChip(g, selected = g == group, onClick = { group = g })
                }
            }
        }
        if (equipmentOptions.size > 2) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(equipmentOptions) { e ->
                    CleanFilterChip(
                        if (e == ALL) "Any equipment" else ExerciseSearch.equipmentLabel(e),
                        selected = e == equipment,
                        onClick = { equipment = e }
                    )
                }
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp)
        ) {
            if (visible.isEmpty()) {
                item {
                    Text(
                        when {
                            group == FAVOURITES && query.isBlank() -> "No favourites yet. Tap the star on an exercise to add it."
                            group == CUSTOM && query.isBlank() -> "No custom exercises yet. Tap + Custom to create your own."
                            query.isBlank() -> "No exercises for this filter."
                            group != ALL || equipment != ALL -> "No exercises match \"$query\" here. Try All or Any equipment."
                            else -> "No exercises match \"$query\"."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = CleanColors.Muted,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                }
            }
            items(visible, key = { it.id }) { ex ->
                LaunchedEffect(ex.id, active) { onRowShown(ex) }
                ExerciseRow(
                    exercise = ex,
                    subtitle = ex.description.ifBlank {
                        listOf(
                            ExerciseSearch.equipmentLabels(ex.equipment),
                            ExerciseSearch.muscleLabel(ex.muscleGroup.ifBlank { ex.region })
                        ).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                    },
                    lifters = state.activeLifters,
                    oneRepMaxFor = { id -> state.oneRepMax(id, ex.id) },
                    unit = state.unit,
                    onClick = { onOpenExercise(ex) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (ex.isCustom && onUpdateCustom != null) {
                                IconButton(onClick = {
                                    editingCustom = state.customExercises.firstOrNull { it.id == ex.id }
                                }) {
                                    Icon(
                                        Icons.Outlined.Edit,
                                        contentDescription = "Edit ${ex.name}",
                                        tint = CleanColors.Muted
                                    )
                                }
                            }
                            IconButton(onClick = { onToggleFavorite(ex) }) {
                                Icon(
                                    if (ex.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                    contentDescription = if (ex.isFavorite) "Remove from favourites" else "Add to favourites",
                                    tint = if (ex.isFavorite) CleanColors.Accent else CleanColors.Muted
                                )
                            }
                        }
                    }
                )
            }
        }
    }
}

private fun equipmentParts(equipment: String): List<String> =
    equipment.split(',', '/').map { it.trim() }.filter { it.isNotEmpty() }
