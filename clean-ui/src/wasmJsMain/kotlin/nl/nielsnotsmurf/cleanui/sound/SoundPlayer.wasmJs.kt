package nl.nielsnotsmurf.cleanui.sound

// Web Audio + layered Android Chrome background keep-alive:
// 1. Gesture unlock primes AudioContext and a static same-origin 16-bit keepalive.wav (<audio>)
//    played at volume = 1.0 (never double-attenuated) so Chromium's AudioStreamMonitor sees active
//    media playback under strict CSP (media-src 'self'; worker-src 'self').
// 2. MediaSession metadata + playbackState = 'playing' + nexttrack skip handler scoped strictly to
//    active rest (toggled via setWebKeepAliveEnabled for Spotify/music coexistence).
// 3. Shared WebRestClock (rest-worker.js) + visibilitychange/pageshow/focus resync with a 10s
//    anti-zombie-beep guard and ServiceWorkerRegistration.showNotification + vibrate fallback.

private var initialized = false
private var keepAliveEnabled = true
private var skipRestHandler: (() -> Unit)? = null

private data class ActiveRestCue(
    val sessionId: Long,
    val endsAtMs: Double,
    val beepLeadMs: Int,
    val nextExerciseName: String,
    val sfx: Sfx,
    val render: () -> ShortArray,
    var beeped: Boolean = false
)

private var activeCue: ActiveRestCue? = null
private val buffers = HashMap<Sfx, JsAny>()

private fun ensureWebAudioHooks() {
    if (initialized) return
    initialized = true
    keepAliveEnabled = jsReadKeepAlivePref()
    jsInstallGestureUnlock()

    WebRestClock.onBeepLead { sid, remMs ->
        val cue = activeCue ?: return@onBeepLead
        if (cue.sessionId != sid || cue.beeped) return@onBeepLead
        // If AudioContext stayed suspended or drifted, play the lead cue directly on worker wake.
        if (jsNeedsWorkerAudioFallback()) {
            cue.beeped = true
            playPcm(cue.sfx, cue.render)
        } else {
            // Re-anchor only if the scheduled cue hasn't started yet and drifted > 300ms.
            bufferFor(cue.sfx, cue.render)?.let { buf ->
                val delaySec = ((cue.endsAtMs - jsNow()) / 1000.0) - (cue.beepLeadMs / 1000.0)
                if (delaySec >= 0.05) {
                    jsRescheduleIfDrifted(buf, delaySec) {
                        val c = activeCue
                        if (c != null && c.sessionId == sid) c.beeped = true
                    }
                }
            }
        }
    }

    WebRestClock.onExpired { sid, overdueMs ->
        val cue = activeCue ?: return@onExpired
        if (cue.sessionId != sid) return@onExpired
        if (!cue.beeped) {
            cue.beeped = true
            // Only play fallback REST_OVER if the scheduled audio-clock cue isn't already playing.
            // (Sfx.REST_END ends ~500ms AFTER endsAtMs, so onended fires slightly after onExpired.)
            if (!jsIsQueuedAudioActive() && overdueMs <= 10_000) {
                jsCancelAudioClockOnly()
                playPcm(Sfx.REST_OVER) {
                    if (cue.sfx == Sfx.REST_OVER) cue.render() else renderFallbackRestOver()
                }
            }
        }
        if (jsIsHidden()) {
            jsNotifyRestOver(cue.nextExerciseName)
        }
        jsVibrateRestOver()
        stopRestKeepAliveOnly()
        activeCue = null
    }

    WebRestClock.onVisible {
        val cue = activeCue ?: return@onVisible
        val remainingMs = cue.endsAtMs - jsNow()
        if (remainingMs <= 0.0) {
            val alreadyPlaying = jsIsQueuedAudioActive()
            if (!alreadyPlaying) {
                jsCancelAudioClockOnly()
            }
            if (!cue.beeped) {
                cue.beeped = true
                // Anti-zombie-beep: if overdue <= 10s and audio clock wasn't playing, play one short chime.
                if (!alreadyPlaying && -remainingMs <= 10_000.0) {
                    playPcm(Sfx.REST_OVER) {
                        if (cue.sfx == Sfx.REST_OVER) cue.render() else renderFallbackRestOver()
                    }
                }
            }
            stopRestKeepAliveOnly()
            activeCue = null
        } else if (!cue.beeped) {
            val startInSec = (remainingMs - cue.beepLeadMs) / 1000.0
            if (startInSec >= 0.05) {
                bufferFor(cue.sfx, cue.render)?.let { buf ->
                    val sid = cue.sessionId
                    jsRescheduleIfDrifted(buf, startInSec) {
                        val c = activeCue
                        if (c != null && c.sessionId == sid) c.beeped = true
                    }
                }
            }
        }
    }
}

private fun renderFallbackRestOver(): ShortArray {
    // 2 quick high chimes at 1568 Hz -> 2093 Hz (matches CleanSounds.REST_OVER envelope).
    val rate = CleanSounds.RATE
    val notes = listOf(1568.0 to 90, 0.0 to 60, 1568.0 to 90, 0.0 to 60, 2093.0 to 200)
    val total = notes.sumOf { it.second } * rate / 1000
    val out = ShortArray(total)
    var i = 0
    for ((hz, ms) in notes) {
        val n = ms * rate / 1000
        for (k in 0 until n) {
            if (hz > 0.0) {
                val t = k.toDouble() / rate
                val attack = kotlin.math.min(1.0, k / (0.003 * rate))
                val release = kotlin.math.min(1.0, (n - k) / (0.004 * rate))
                val env = attack * release * kotlin.math.exp(-t * 18.0)
                val w = 2.0 * kotlin.math.PI * hz * t
                val s = (kotlin.math.sin(w) + 0.18 * kotlin.math.sin(3.0 * w)) / 1.18
                out[i] = (s * env * 0.55f * Short.MAX_VALUE).toInt().toShort()
            }
            i++
        }
    }
    return out
}

actual fun setWebKeepAliveEnabled(enabled: Boolean) {
    keepAliveEnabled = enabled
    jsWriteKeepAlivePref(enabled)
    if (!enabled) stopRestKeepAliveOnly()
}

fun isWebKeepAliveEnabled(): Boolean {
    ensureWebAudioHooks()
    return keepAliveEnabled
}

/** Wires Android lock-screen MediaSession next-track action to skip rest on Web. */
fun setWebMediaSkipRestHandler(handler: (() -> Unit)?) {
    skipRestHandler = handler
    jsSetMediaSkipHandler { skipRestHandler?.invoke() }
}

/** Returns "granted", "denied", "default", or "unsupported". */
fun webNotificationPermission(): String = jsNotificationPermission()

/** Must be invoked inside a user click/tap gesture. */
fun requestWebNotificationPermission(onResult: (String) -> Unit) {
    jsRequestNotificationPermission(onResult)
}

private fun stopRestKeepAliveOnly() {
    runCatching { jsStopKeepAliveAndMediaSession() }
}

private fun bufferFor(sfx: Sfx, render: () -> ShortArray): JsAny? = buffers[sfx] ?: run {
    val pcm = render()
    val b = jsNewBuffer(pcm.size, CleanSounds.RATE) ?: return null
    val channel = jsChannel(b)
    for (i in pcm.indices) jsSetSample(channel, i, pcm[i] / 32768.0)
    b.also { buffers[sfx] = it }
}

internal actual fun playPcm(sfx: Sfx, render: () -> ShortArray) {
    runCatching {
        ensureWebAudioHooks()
        val isWorkoutSfx = sfx != Sfx.TAP && sfx != Sfx.NAV
        bufferFor(sfx, render)?.let { jsPlay(it, isWorkoutSfx) }
    }
}

internal actual fun schedulePcm(
    sfx: Sfx,
    delayMs: Long,
    sessionId: Long,
    nextExerciseName: String,
    render: () -> ShortArray
) {
    runCatching {
        ensureWebAudioHooks()
        val leadMs = if (sfx == Sfx.REST_END) 3_000 else 0
        val startDelay = delayMs.coerceAtLeast(0L)
        val totalRestMs = startDelay + leadMs
        val endsAtMs = jsNow() + totalRestMs.toDouble()
        val effectiveSession = if (sessionId > 0L) sessionId else endsAtMs.toLong()
        activeCue = ActiveRestCue(
            sessionId = effectiveSession,
            endsAtMs = endsAtMs,
            beepLeadMs = leadMs,
            nextExerciseName = nextExerciseName,
            sfx = sfx,
            render = render
        )
        if (keepAliveEnabled && totalRestMs > 0L) {
            jsStartKeepAliveAndMediaSession(nextExerciseName, totalRestMs / 1000.0)
        }
        bufferFor(sfx, render)?.let { buf ->
            jsPlayAt(buf, startDelay / 1000.0) {
                val c = activeCue
                if (c != null && c.sessionId == effectiveSession) {
                    c.beeped = true
                }
            }
        }
    }
}

internal actual fun cancelScheduledPcm() {
    runCatching {
        activeCue = null
        jsCancelAudioClockOnly()
        jsStopKeepAliveAndMediaSession()
    }
}

private fun jsNow(): Double = js("Date.now()")

private fun jsIsHidden(): Boolean = js("(typeof document !== 'undefined' && document.visibilityState === 'hidden')")

private fun jsReadKeepAlivePref(): Boolean = js(
    """(() => {
        try { return localStorage.getItem('cable_web_keepalive') !== '0'; } catch (e) { return true; }
    })()"""
)

private fun jsWriteKeepAlivePref(enabled: Boolean): Unit = js(
    """{
        try { localStorage.setItem('cable_web_keepalive', enabled ? '1' : '0'); } catch (e) {}
    }"""
)

private fun jsInstallGestureUnlock(): Unit = js(
    """{
        if (window.__cleanUiGestureHooked) return;
        window.__cleanUiGestureHooked = true;
        const unlock = () => {
            try {
                const C = window.AudioContext || window.webkitAudioContext;
                if (C) {
                    window.__cleanUiAudio = window.__cleanUiAudio || new C();
                    if (window.__cleanUiAudio.state === 'suspended') {
                        window.__cleanUiAudio.resume().catch(() => {});
                    }
                }
            } catch (e) {}
            try {
                let el = document.getElementById('cable-keepalive');
                if (!el && typeof document !== 'undefined' && document.body) {
                    el = document.createElement('audio');
                    el.id = 'cable-keepalive';
                    el.src = 'keepalive.wav';
                    el.loop = true;
                    el.playsInline = true;
                    el.preload = 'auto';
                    el.volume = 1.0;
                    el.style.display = 'none';
                    document.body.appendChild(el);
                }
                if (el && !window.__cleanUiAudioElPrimed) {
                    const p = el.play();
                    if (p && p.then) {
                        p.then(() => {
                            window.__cleanUiAudioElPrimed = true;
                            if (!window.__cleanUiKeepAliveActive) el.pause();
                        }).catch(() => {});
                    }
                }
            } catch (e) {}
        };
        if (typeof window !== 'undefined') {
            window.addEventListener('pointerdown', unlock, { passive: true });
            window.addEventListener('keydown', unlock, { passive: true });
        }
    }"""
)

private fun jsNewBuffer(length: Int, rate: Int): JsAny? = js(
    """(() => {
        const C = window.AudioContext || window.webkitAudioContext;
        if (!C) return null;
        window.__cleanUiAudio = window.__cleanUiAudio || new C();
        return window.__cleanUiAudio.createBuffer(1, length, rate);
    })()"""
)

private fun jsChannel(buffer: JsAny): JsAny = js("buffer.getChannelData(0)")

private fun jsSetSample(channel: JsAny, index: Int, value: Double): Unit = js("{ channel[index] = value; }")

private fun jsPlay(buffer: JsAny, isWorkoutSfx: Boolean): Unit = js(
    """{
        const c = window.__cleanUiAudio;
        if (!c) return;
        if (c.state === 'suspended') c.resume().catch(() => {});
        if (isWorkoutSfx && window.__cleanUiActiveWorkoutSfx) {
            try { window.__cleanUiActiveWorkoutSfx.stop(); } catch (e) {}
            window.__cleanUiActiveWorkoutSfx = null;
        }
        const s = c.createBufferSource();
        s.buffer = buffer;
        s.connect(c.destination);
        if (isWorkoutSfx) {
            window.__cleanUiActiveWorkoutSfx = s;
            s.onended = () => {
                if (window.__cleanUiActiveWorkoutSfx === s) window.__cleanUiActiveWorkoutSfx = null;
            };
        }
        s.start();
    }"""
)

private fun jsPlayAt(buffer: JsAny, delaySeconds: Double, onFired: () -> Unit): Unit = js(
    """{
        const c = window.__cleanUiAudio;
        if (!c) return;
        if (c.state === 'suspended') c.resume().catch(() => {});
        if (window.__cleanUiQueued) { try { window.__cleanUiQueued.stop(); } catch (e) {} }
        const s = c.createBufferSource();
        s.buffer = buffer;
        s.connect(c.destination);
        const startAt = c.currentTime + Math.max(0, delaySeconds);
        window.__cleanUiQueuedTargetAudioTime = startAt;
        window.__cleanUiQueuedWallStartMs = Date.now() + Math.max(0, delaySeconds) * 1000;
        s.onended = () => {
            if (window.__cleanUiQueued === s) {
                window.__cleanUiQueued = null;
                onFired();
            }
        };
        s.start(startAt);
        window.__cleanUiQueued = s;
    }"""
)

private fun jsRescheduleIfDrifted(buffer: JsAny, delaySeconds: Double, onFired: () -> Unit): Unit = js(
    """{
        const c = window.__cleanUiAudio;
        if (!c) return;
        if (c.state === 'suspended') c.resume().catch(() => {});
        const expected = c.currentTime + Math.max(0, delaySeconds);
        const prev = window.__cleanUiQueuedTargetAudioTime || 0;
        // Never cancel and replay a cue that has already begun (or is within 150ms of starting).
        if (window.__cleanUiQueued && c.currentTime >= prev - 0.15) return;
        if (!window.__cleanUiQueued || Math.abs(expected - prev) > 0.3) {
            if (window.__cleanUiQueued) { try { window.__cleanUiQueued.stop(); } catch (e) {} }
            const s = c.createBufferSource();
            s.buffer = buffer;
            s.connect(c.destination);
            window.__cleanUiQueuedTargetAudioTime = expected;
            s.onended = () => {
                if (window.__cleanUiQueued === s) {
                    window.__cleanUiQueued = null;
                    onFired();
                }
            };
            s.start(expected);
            window.__cleanUiQueued = s;
        }
    }"""
)

private fun jsIsQueuedAudioActive(): Boolean = js(
    """(() => {
        const c = window.__cleanUiAudio;
        if (!c || c.state !== 'running' || !window.__cleanUiQueued) return false;
        const target = window.__cleanUiQueuedTargetAudioTime || 0;
        // True when the audio clock has actually reached (or is within 0.5s of) the scheduled cue.
        return c.currentTime >= target - 0.5;
    })()"""
)

private fun jsNeedsWorkerAudioFallback(): Boolean = js(
    """(() => {
        const c = window.__cleanUiAudio;
        if (!c) return true;
        return c.state !== 'running';
    })()"""
)

private fun jsCancelAudioClockOnly(): Unit = js(
    """{
        if (window.__cleanUiQueued) { try { window.__cleanUiQueued.stop(); } catch (e) {} }
        window.__cleanUiQueued = null;
        window.__cleanUiQueuedTargetAudioTime = 0;
    }"""
)

private fun jsStartKeepAliveAndMediaSession(nextExerciseName: String, durationSec: Double): Unit = js(
    """{
        window.__cleanUiKeepAliveActive = true;
        try {
            let el = document.getElementById('cable-keepalive');
            if (!el && typeof document !== 'undefined' && document.body) {
                el = document.createElement('audio');
                el.id = 'cable-keepalive';
                el.src = 'keepalive.wav';
                el.loop = true;
                el.playsInline = true;
                el.volume = 1.0;
                el.style.display = 'none';
                document.body.appendChild(el);
            }
            if (el) {
                el.volume = 1.0;
                el.play().catch(() => {});
            }
        } catch (e) {}
        try {
            if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
                const title = nextExerciseName ? ('Rest · Up next: ' + nextExerciseName) : 'Rest timer';
                navigator.mediaSession.metadata = new MediaMetadata({
                    title: title,
                    artist: 'Trainer+',
                    album: 'Vitruvian Trainer',
                    artwork: [{ src: 'icons/icon-192.png', sizes: '192x192', type: 'image/png' }]
                });
                navigator.mediaSession.playbackState = 'playing';
                if (navigator.mediaSession.setPositionState && durationSec > 0) {
                    navigator.mediaSession.setPositionState({ duration: durationSec, playbackRate: 1.0, position: 0 });
                }
            }
        } catch (e) {}
    }"""
)

private fun jsStopKeepAliveAndMediaSession(): Unit = js(
    """{
        window.__cleanUiKeepAliveActive = false;
        try {
            const el = document.getElementById('cable-keepalive');
            if (el) el.pause();
        } catch (e) {}
        try {
            if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
                navigator.mediaSession.playbackState = 'none';
            }
        } catch (e) {}
    }"""
)

private fun jsSetMediaSkipHandler(onSkip: () -> Unit): Unit = js(
    """{
        try {
            if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
                navigator.mediaSession.setActionHandler('nexttrack', () => onSkip());
            }
        } catch (e) {}
    }"""
)

private fun jsNotificationPermission(): String = js(
    """(() => {
        if (typeof Notification === 'undefined') return 'unsupported';
        return Notification.permission || 'default';
    })()"""
)

private fun jsRequestNotificationPermission(onResult: (String) -> Unit): Unit = js(
    """{
        if (typeof Notification === 'undefined') { onResult('unsupported'); return; }
        try {
            Notification.requestPermission().then((res) => onResult(res || 'default')).catch(() => onResult('denied'));
        } catch (e) {
            onResult('denied');
        }
    }"""
)

private fun jsNotifyRestOver(nextExerciseName: String): Unit = js(
    """{
        try {
            if (typeof Notification === 'undefined' || Notification.permission !== 'granted') return;
            if (typeof navigator === 'undefined' || !('serviceWorker' in navigator)) return;
            const body = nextExerciseName ? ('Up next: ' + nextExerciseName) : 'Ready for your next set';
            navigator.serviceWorker.ready.then((reg) => {
                if (reg && reg.showNotification) {
                    reg.showNotification('Rest over', {
                        body: body,
                        tag: 'cable-rest-over',
                        renotify: true,
                        silent: false,
                        vibrate: [200, 100, 200],
                        icon: 'icons/icon-192.png'
                    });
                }
            }).catch(() => {});
        } catch (e) {}
    }"""
)

private fun jsVibrateRestOver(): Unit = js(
    """{
        try {
            if (typeof navigator !== 'undefined' && navigator.vibrate) {
                navigator.vibrate([200, 100, 200]);
            }
        } catch (e) {}
    }"""
)
