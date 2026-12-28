package nl.nielsnotsmurf.cleanui.sound

/**
 * Shared same-origin Web Worker + visibilitychange clock for web rest & timed bodyweight countdowns.
 * Lives in :clean-ui/wasmJsMain with a public API so both SoundPlayer.wasmJs.kt (:clean-ui) and
 * WebTrainerGateway.kt (:web-app) share one ticker with zero module inversion.
 * Falls back safely to setInterval when static worker assets are unavailable (e.g., Karma tests).
 */
object WebRestClock {
    private var started = false
    private val tickListeners = mutableListOf<(Long, Int) -> Unit>()
    private val beepLeadListeners = mutableListOf<(Long, Int) -> Unit>()
    private val expiredListeners = mutableListOf<(Long, Int) -> Unit>()
    private val visibilityListeners = mutableListOf<() -> Unit>()

    private fun ensureInit() {
        if (started) return
        started = true
        jsInitClock(
            onTick = { sid, remSec ->
                val id = sid.toLong()
                tickListeners.toList().forEach { it(id, remSec) }
            },
            onBeepLead = { sid, remMs ->
                val id = sid.toLong()
                beepLeadListeners.toList().forEach { it(id, remMs) }
            },
            onExpired = { sid, overdueMs ->
                val id = sid.toLong()
                expiredListeners.toList().forEach { it(id, overdueMs) }
            },
            onVisible = {
                visibilityListeners.toList().forEach { it() }
            }
        )
    }

    fun start(sessionId: Long, endsAtMs: Long, beepLeadMs: Int = 3000) {
        ensureInit()
        jsStartClock(sessionId.toDouble(), endsAtMs.toDouble(), beepLeadMs)
    }

    fun stop() {
        if (!started) return
        jsStopClock()
    }

    fun onTick(listener: (sessionId: Long, remainingSec: Int) -> Unit): () -> Unit {
        ensureInit()
        tickListeners += listener
        return { tickListeners -= listener }
    }

    fun onBeepLead(listener: (sessionId: Long, remainingMs: Int) -> Unit): () -> Unit {
        ensureInit()
        beepLeadListeners += listener
        return { beepLeadListeners -= listener }
    }

    fun onExpired(listener: (sessionId: Long, overdueMs: Int) -> Unit): () -> Unit {
        ensureInit()
        expiredListeners += listener
        return { expiredListeners -= listener }
    }

    fun onVisible(listener: () -> Unit): () -> Unit {
        ensureInit()
        visibilityListeners += listener
        return { visibilityListeners -= listener }
    }
}

private fun jsInitClock(
    onTick: (Double, Int) -> Unit,
    onBeepLead: (Double, Int) -> Unit,
    onExpired: (Double, Int) -> Unit,
    onVisible: () -> Unit
): Unit = js(
    """{
        const st = window.__cleanUiClock || (window.__cleanUiClock = {
            worker: null,
            fallbackTimer: null,
            sessionId: 0,
            endsAtMs: 0,
            beepLeadMs: 3000,
            lastSec: -1,
            leadSent: false,
            expiredSent: false,
            active: false,
            hooked: false
        });
        st.onTick = onTick;
        st.onBeepLead = onBeepLead;
        st.onExpired = onExpired;
        st.onVisible = onVisible;

        const dispatch = (msg) => {
            if (!msg || !st.active || msg.sessionId !== st.sessionId) return;
            if (msg.type === 'tick') {
                st.onTick(msg.sessionId, msg.remainingSec | 0);
            } else if (msg.type === 'beep_lead') {
                st.onBeepLead(msg.sessionId, msg.remainingMs | 0);
            } else if (msg.type === 'expired') {
                st.active = false;
                st.onExpired(msg.sessionId, msg.overdueMs | 0);
            }
        };
        st.dispatch = dispatch;

        if (!st.worker && typeof Worker !== 'undefined') {
            try {
                const w = new Worker('rest-worker.js');
                w.onmessage = (ev) => dispatch(ev.data);
                w.onerror = () => {
                    try { w.terminate(); } catch (e) {}
                    st.worker = null;
                };
                st.worker = w;
            } catch (e) {
                st.worker = null;
            }
        }

        if (!st.hooked) {
            st.hooked = true;
            const wake = () => {
                if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
                if (st.active) {
                    const remMs = st.endsAtMs - Date.now();
                    const remSec = Math.max(0, Math.ceil(remMs / 1000));
                    st.onTick(st.sessionId, remSec | 0);
                    if (remMs <= 0 && !st.expiredSent) {
                        st.expiredSent = true;
                        st.active = false;
                        st.onExpired(st.sessionId, Math.max(0, -remMs) | 0);
                    }
                }
                if (st.onVisible) st.onVisible();
            };
            if (typeof document !== 'undefined') {
                document.addEventListener('visibilitychange', wake);
            }
            if (typeof window !== 'undefined') {
                window.addEventListener('pageshow', wake);
                window.addEventListener('focus', wake);
            }
        }
    }"""
)

private fun jsStartClock(sessionId: Double, endsAtMs: Double, beepLeadMs: Int): Unit = js(
    """{
        const st = window.__cleanUiClock;
        if (!st) return;
        if (st.fallbackTimer) { clearInterval(st.fallbackTimer); st.fallbackTimer = null; }
        st.sessionId = sessionId;
        st.endsAtMs = endsAtMs;
        st.beepLeadMs = beepLeadMs;
        st.lastSec = -1;
        st.leadSent = false;
        st.expiredSent = false;
        st.active = true;
        if (st.worker) {
            try {
                st.worker.postMessage({ cmd: 'start', sessionId: sessionId, endsAtMs: endsAtMs, beepLeadMs: beepLeadMs });
                return;
            } catch (e) {
                st.worker = null;
            }
        }
        // Fallback when Web Worker is unavailable (e.g. unit tests without static assets).
        st.fallbackTimer = setInterval(() => {
            if (!st.active) { clearInterval(st.fallbackTimer); st.fallbackTimer = null; return; }
            const remMs = st.endsAtMs - Date.now();
            const remSec = Math.max(0, Math.ceil(remMs / 1000));
            if (remSec !== st.lastSec) {
                st.lastSec = remSec;
                st.dispatch({ type: 'tick', sessionId: st.sessionId, remainingSec: remSec, remainingMs: Math.max(0, remMs) });
            }
            if (!st.leadSent && remMs > 0 && remMs <= st.beepLeadMs) {
                st.leadSent = true;
                st.dispatch({ type: 'beep_lead', sessionId: st.sessionId, remainingMs: remMs });
            }
            if (remMs <= 0 && !st.expiredSent) {
                st.expiredSent = true;
                clearInterval(st.fallbackTimer);
                st.fallbackTimer = null;
                st.dispatch({ type: 'expired', sessionId: st.sessionId, overdueMs: Math.max(0, -remMs) });
            }
        }, 250);
    }"""
)

private fun jsStopClock(): Unit = js(
    """{
        const st = window.__cleanUiClock;
        if (!st) return;
        st.active = false;
        if (st.fallbackTimer) { clearInterval(st.fallbackTimer); st.fallbackTimer = null; }
        if (st.worker) {
            try { st.worker.postMessage({ cmd: 'stop' }); } catch (e) {}
        }
    }"""
)
