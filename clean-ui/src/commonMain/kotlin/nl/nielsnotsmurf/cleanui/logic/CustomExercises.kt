package nl.nielsnotsmurf.cleanui.logic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import nl.nielsnotsmurf.cleanui.model.ExerciseCard

/**
 * User-created custom exercise stored in CleanUiStore (Android DataStore + Web localStorage)
 * and carried automatically in PersonalData JSON backups. Uses manual JSON serialization so
 * R8 minification in Play Store release builds never strips serializers.
 */
data class CustomExercise(
    val id: String,
    val name: String,
    val isBodyweight: Boolean,
    val region: String,
    val muscleGroup: String = "",
    val equipment: List<String> = emptyList(),
    val cableConfig: String = "DOUBLE",
    val isFavorite: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
) {
    fun toCard(lastPerformedAt: Long? = null): ExerciseCard {
        val cleanName = name.trim()
        val cleanRegion = region.trim()
        val primaryMuscle = muscleGroup.trim().ifBlank { cleanRegion }
        val cleanEquip = if (isBodyweight) emptyList() else equipment.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        // Use "Cables" sentinel when a custom cable exercise has no optional attachment selected so
        // ExerciseCard.isBodyweight and MainViewModel.isBodyweightExercise never misclassify it as bodyweight.
        val equipStr = if (isBodyweight) "Bodyweight" else cleanEquip.joinToString(", ").ifBlank { "Cables" }
        val musclesList = listOfNotNull(primaryMuscle.ifBlank { null }, cleanRegion.ifBlank { null }).distinct()
        val descEquip = if (isBodyweight) listOf("Bodyweight") else cleanEquip
        return ExerciseCard(
            id = id,
            name = cleanName,
            muscleGroup = primaryMuscle,
            equipment = equipStr,
            cableConfig = if (isBodyweight) "DOUBLE" else if (cableConfig == "SINGLE") "SINGLE" else "DOUBLE",
            isFavorite = isFavorite,
            lastPerformedAt = lastPerformedAt,
            popularity = 0f,
            region = cleanRegion,
            muscles = musclesList,
            description = ExerciseSearch.describe(cleanName, musclesList, descEquip, cleanRegion),
            isCustom = true
        )
    }
}

object CustomExercises {
    const val ID_PREFIX = "custom_"
    const val MAX_NAME_LENGTH = 60
    val ALLOWED_REGIONS = listOf("Chest", "Back", "Shoulders", "Arms", "Legs", "Core")
    val ALLOWED_EQUIPMENT = listOf("Handles", "Bar", "Rope", "Bench", "Straps", "Belt")

    fun generateId(nowMs: Long, nonce: Int = 0): String {
        val ts = nowMs.coerceAtLeast(1L).toString(36)
        val n = (nonce and 0xFFFF).toString(36)
        return "${ID_PREFIX}${ts}_${n}"
    }

    fun isValidId(id: String): Boolean =
        id.startsWith(ID_PREFIX) && !id.contains("::") && !id.contains("|") && id.length > ID_PREFIX.length

    /** Returns an error message when invalid, or null when valid. */
    fun validate(name: String, region: String): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "Enter an exercise name."
        if (trimmed.length > MAX_NAME_LENGTH) return "Keep the name under $MAX_NAME_LENGTH characters."
        if (region.isNotBlank() && region !in ALLOWED_REGIONS) return "Pick a valid muscle group."
        return null
    }

    fun encode(exercises: List<CustomExercise>): String = buildJsonArray {
        exercises.forEach { ex ->
            add(buildJsonObject {
                put("id", ex.id)
                put("name", ex.name.trim().take(MAX_NAME_LENGTH))
                put("bodyweight", ex.isBodyweight)
                put("region", ex.region)
                if (ex.muscleGroup.isNotBlank()) put("muscleGroup", ex.muscleGroup.trim())
                if (!ex.isBodyweight && ex.equipment.isNotEmpty()) {
                    put("equipment", JsonArray(ex.equipment.map(::JsonPrimitive)))
                }
                put("cableConfig", if (ex.isBodyweight) "DOUBLE" else if (ex.cableConfig == "SINGLE") "SINGLE" else "DOUBLE")
                if (ex.isFavorite) put("favorite", true)
                if (ex.createdAt > 0L) put("createdAt", ex.createdAt)
                if (ex.updatedAt > 0L) put("updatedAt", ex.updatedAt)
            })
        }
    }.toString()

    /** Reads what [encode] wrote; skips malformed entries individually rather than dropping the list. */
    fun decode(json: String?): List<CustomExercise> {
        if (json.isNullOrBlank()) return emptyList()
        val array = runCatching { Json.parseToJsonElement(json).jsonArray }.getOrNull() ?: return emptyList()
        val seen = mutableSetOf<String>()
        return array.mapNotNull { elem ->
            runCatching {
                val o = elem.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!isValidId(id) || !seen.add(id)) return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.contentOrNull?.trim()?.take(MAX_NAME_LENGTH).orEmpty()
                if (name.isEmpty()) return@mapNotNull null
                val isBw = o["bodyweight"]?.jsonPrimitive?.booleanOrNull ?: false
                val rawRegion = o["region"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val region = if (rawRegion in ALLOWED_REGIONS) rawRegion else ALLOWED_REGIONS.first()
                val muscleGroup = o["muscleGroup"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val equipment = if (isBw) emptyList() else o["equipment"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    .orEmpty()
                val cable = if (isBw) "DOUBLE" else o["cableConfig"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it == "SINGLE" || it == "DOUBLE" } ?: "DOUBLE"
                CustomExercise(
                    id = id,
                    name = name,
                    isBodyweight = isBw,
                    region = region,
                    muscleGroup = muscleGroup,
                    equipment = equipment,
                    cableConfig = cable,
                    isFavorite = o["favorite"]?.jsonPrimitive?.booleanOrNull ?: false,
                    createdAt = o["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                    updatedAt = o["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
                )
            }.getOrNull()
        }
    }

    /** Merges local and imported custom exercises by id: file wins on id collision, local-only survive. */
    fun merge(local: List<CustomExercise>, fromFile: List<CustomExercise>): List<CustomExercise> {
        val fileIds = fromFile.map { it.id }.toSet()
        return local.filter { it.id !in fileIds } + fromFile
    }
}
