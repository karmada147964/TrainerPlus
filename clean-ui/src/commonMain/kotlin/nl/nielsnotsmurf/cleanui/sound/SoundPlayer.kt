package nl.nielsnotsmurf.cleanui.sound

/**
 * Plays mono 16-bit PCM at [CleanSounds.RATE]. [render] runs at most once per [sfx];
 * the platform keeps the result and replays it. Never blocks the caller.
 */
internal expect fun playPcm(sfx: Sfx, render: () -> ShortArray)

/**
 * Plays [sfx] after [delayMs], also when the app is in the background or the browser tab is hidden.
 * [sessionId] monotonically identifies the active rest cycle; [nextExerciseName] labels MediaSession
 * and hidden-tab notifications on the web. A new call replaces the pending one.
 */
internal expect fun schedulePcm(
    sfx: Sfx,
    delayMs: Long,
    sessionId: Long = 0L,
    nextExerciseName: String = "",
    render: () -> ShortArray
)

/** Drops the sound queued by [schedulePcm], if it hasn't played yet. */
internal expect fun cancelScheduledPcm()

/** Enables or disables web background audio keep-alive (no-op on Android). */
expect fun setWebKeepAliveEnabled(enabled: Boolean)
