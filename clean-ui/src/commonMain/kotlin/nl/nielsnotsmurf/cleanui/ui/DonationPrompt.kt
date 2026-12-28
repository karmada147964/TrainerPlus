package nl.nielsnotsmurf.cleanui.ui

import androidx.compose.runtime.Composable
import nl.nielsnotsmurf.cleanui.data.CleanUiStore

/** Disabled in Trainer+. Kept as a no-op stub so partial file overlays never leave stale prompts behind. */
@Composable
fun DonationPrompt(store: CleanUiStore, allowed: Boolean) = Unit
