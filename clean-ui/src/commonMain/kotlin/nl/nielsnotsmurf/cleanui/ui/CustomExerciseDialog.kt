package nl.nielsnotsmurf.cleanui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nl.nielsnotsmurf.cleanui.logic.CustomExercise
import nl.nielsnotsmurf.cleanui.logic.CustomExercises
import nl.nielsnotsmurf.cleanui.logic.Routine
import nl.nielsnotsmurf.cleanui.sound.clickSounds
import nl.nielsnotsmurf.cleanui.theme.CleanColors
import nl.nielsnotsmurf.cleanui.ui.components.CleanFilterChip
import nl.nielsnotsmurf.cleanui.ui.components.SectionLabel

/**
 * Create or edit a user-defined custom exercise (Bodyweight or Cable).
 * Built-in library exercises remain read-only; editing an existing custom exercise also offers Delete
 * with a confirmation naming any routines that reference it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomExerciseDialog(
    initial: CustomExercise?,
    affectedRoutines: List<Routine>,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        isBodyweight: Boolean,
        region: String,
        muscleGroup: String,
        equipment: List<String>,
        cableConfig: String
    ) -> String?,
    onDelete: (() -> Unit)? = null
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var isBodyweight by remember(initial) { mutableStateOf(initial?.isBodyweight ?: true) }
    var region by remember(initial) { mutableStateOf(initial?.region?.takeIf { it in CustomExercises.ALLOWED_REGIONS } ?: CustomExercises.ALLOWED_REGIONS.first()) }
    var muscleGroup by remember(initial) { mutableStateOf(initial?.muscleGroup.orEmpty()) }
    var equipment by remember(initial) { mutableStateOf(initial?.equipment.orEmpty().toSet()) }
    var cableConfig by remember(initial) { mutableStateOf(initial?.cableConfig ?: "DOUBLE") }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    if (confirmDelete && initial != null && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            modifier = Modifier.clickSounds(),
            containerColor = CleanColors.Background,
            title = { Text("Delete \"${initial.name}\"?") },
            text = {
                val routineNote = when {
                    affectedRoutines.isEmpty() -> "Your past workout history stays intact."
                    affectedRoutines.size == 1 -> "It will be removed from \"${affectedRoutines.first().name}\". Past workout history stays intact."
                    else -> "It will be removed from ${affectedRoutines.size} routines (${affectedRoutines.take(3).joinToString { it.name }}). Past workout history stays intact."
                }
                Text(routineNote, style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text("Delete", color = CleanColors.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.clickSounds(),
        containerColor = CleanColors.Background,
        title = { Text(if (initial == null) "Add custom exercise" else "Edit exercise") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(CustomExercises.MAX_NAME_LENGTH); error = null },
                    label = { Text("Exercise name") },
                    placeholder = { Text("e.g. Push-ups, Weighted dips") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = CleanColors.Ink)
                )

                SectionLabel("Exercise type")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CleanFilterChip(
                        "Bodyweight",
                        selected = isBodyweight,
                        onClick = { isBodyweight = true }
                    )
                    CleanFilterChip(
                        "Cable",
                        selected = !isBodyweight,
                        onClick = { isBodyweight = false }
                    )
                }
                Text(
                    if (isBodyweight) "No cable load — runs load-free for tracking reps or time."
                    else "Uses Vitruvian cable resistance and 1RM loading.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CleanColors.Muted
                )

                SectionLabel("Muscle group")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CustomExercises.ALLOWED_REGIONS.forEach { r ->
                        CleanFilterChip(r, selected = region == r, onClick = { region = r })
                    }
                }

                OutlinedTextField(
                    value = muscleGroup,
                    onValueChange = { muscleGroup = it.take(40) },
                    label = { Text("Specific muscle (optional)") },
                    placeholder = { Text("e.g. Upper chest, Triceps") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = CleanColors.Ink)
                )

                if (!isBodyweight) {
                    SectionLabel("Equipment (optional)")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CustomExercises.ALLOWED_EQUIPMENT.forEach { eq ->
                            val picked = eq in equipment
                            CleanFilterChip(eq, selected = picked, onClick = {
                                equipment = if (picked) equipment - eq else equipment + eq
                            })
                        }
                    }

                    SectionLabel("Cables")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CleanFilterChip("Both cables", selected = cableConfig != "SINGLE", onClick = { cableConfig = "DOUBLE" })
                        CleanFilterChip("One cable", selected = cableConfig == "SINGLE", onClick = { cableConfig = "SINGLE" })
                    }
                }

                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = CleanColors.Danger)
                }

                if (initial != null && onDelete != null) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Delete exercise", color = CleanColors.Danger)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val err = onSave(
                        name,
                        isBodyweight,
                        region,
                        muscleGroup,
                        if (isBodyweight) emptyList() else CustomExercises.ALLOWED_EQUIPMENT.filter { it in equipment },
                        if (isBodyweight) "DOUBLE" else cableConfig
                    )
                    if (err != null) error = err else onDismiss()
                },
                enabled = name.isNotBlank()
            ) { Text("Save", color = CleanColors.Ink) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
