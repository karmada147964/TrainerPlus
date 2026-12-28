package nl.nielsnotsmurf.cleanui.logic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CustomExercisesTest {

    @Test
    fun `validates name length and allowed regions`() {
        assertNotNull(CustomExercises.validate("   ", "Chest"))
        assertNotNull(CustomExercises.validate("a".repeat(61), "Chest"))
        assertNotNull(CustomExercises.validate("Push-ups", "NotARegion"))
        assertNull(CustomExercises.validate("Push-ups", "Chest"))
    }

    @Test
    fun `bodyweight card has bodyweight equipment and isBodyweight true`() {
        val bw = CustomExercise(
            id = "custom_1",
            name = "Diamond Push-ups",
            isBodyweight = true,
            region = "Chest",
            muscleGroup = "Triceps"
        )
        val card = bw.toCard()
        assertTrue(card.isBodyweight)
        assertTrue(card.isCustom)
        assertEquals("Bodyweight", card.equipment)
        assertEquals("Chest", card.region)
    }

    @Test
    fun `cable card with blank equipment uses Cables sentinel so isBodyweight stays false`() {
        val cable = CustomExercise(
            id = "custom_2",
            name = "Custom Cable Pull",
            isBodyweight = false,
            region = "Back",
            equipment = emptyList(),
            cableConfig = "SINGLE"
        )
        val card = cable.toCard()
        assertFalse(card.isBodyweight)
        assertTrue(card.isCustom)
        assertEquals("Cables", card.equipment)
        assertEquals("SINGLE", card.cableConfig)
    }

    @Test
    fun `round trips through manual json codec and ignores malformed input`() {
        val list = listOf(
            CustomExercise(
                id = "custom_bw",
                name = "Push-ups",
                isBodyweight = true,
                region = "Chest",
                muscleGroup = "Pecs",
                isFavorite = true,
                createdAt = 100L,
                updatedAt = 200L
            ),
            CustomExercise(
                id = "custom_cable",
                name = "Single-Arm Fly",
                isBodyweight = false,
                region = "Chest",
                muscleGroup = "Upper chest",
                equipment = listOf("Handles", "Bench"),
                cableConfig = "SINGLE",
                createdAt = 300L,
                updatedAt = 400L
            )
        )
        val encoded = CustomExercises.encode(list)
        assertEquals(list, CustomExercises.decode(encoded))
        assertEquals(emptyList(), CustomExercises.decode("not valid json"))
        assertEquals(emptyList(), CustomExercises.decode(null))
    }

    @Test
    fun `merge keeps local items adds incoming and resolves same-id conflicts by updatedAt`() {
        val local = listOf(
            CustomExercise("custom_1", "Old Push-ups", true, "Chest", updatedAt = 100L),
            CustomExercise("custom_local", "Pull-ups", true, "Back", updatedAt = 150L)
        )
        val incoming = listOf(
            CustomExercise("custom_1", "Updated Push-ups", true, "Chest", updatedAt = 250L),
            CustomExercise("custom_remote", "Dips", true, "Arms", updatedAt = 200L)
        )
        val merged = CustomExercises.merge(local, incoming).associateBy { it.id }
        assertEquals(3, merged.size)
        assertEquals("Updated Push-ups", merged["custom_1"]?.name)
        assertEquals("Pull-ups", merged["custom_local"]?.name)
        assertEquals("Dips", merged["custom_remote"]?.name)
    }
}
