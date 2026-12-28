// Same-origin Web Worker timer for rest and timed-bodyweight countdowns.
// Driven strictly by wall-clock timestamps (Date.now()) so tab backgrounding or
// timer throttling can never drift or lose elapsed time.

let timer = null;
let sessionId = 0;
let endsAtMs = 0;
let beepLeadMs = 3000;
let lastSec = -1;
let leadSent = false;
let expiredSent = false;

function stopTimer() {
  if (timer !== null) {
    clearInterval(timer);
    timer = null;
  }
}

function tick() {
  const remMs = endsAtMs - Date.now();
  const remSec = Math.max(0, Math.ceil(remMs / 1000));
  if (remSec !== lastSec) {
    lastSec = remSec;
    self.postMessage({
      type: 'tick',
      sessionId: sessionId,
      remainingSec: remSec,
      remainingMs: Math.max(0, remMs)
    });
  }
  if (!leadSent && remMs > 0 && remMs <= beepLeadMs) {
    leadSent = true;
    self.postMessage({
      type: 'beep_lead',
      sessionId: sessionId,
      remainingMs: remMs
    });
  }
  if (remMs <= 0 && !expiredSent) {
    expiredSent = true;
    stopTimer();
    self.postMessage({
      type: 'expired',
      sessionId: sessionId,
      overdueMs: Math.max(0, -remMs)
    });
  }
}

self.onmessage = (ev) => {
  const data = ev.data || {};
  if (data.cmd === 'start') {
    stopTimer();
    sessionId = data.sessionId || 0;
    endsAtMs = data.endsAtMs || 0;
    beepLeadMs = typeof data.beepLeadMs === 'number' ? data.beepLeadMs : 3000;
    lastSec = -1;
    leadSent = false;
    expiredSent = false;
    tick();
    if (!expiredSent) {
      timer = setInterval(tick, 250);
    }
  } else if (data.cmd === 'stop') {
    stopTimer();
    sessionId = 0;
  }
};
