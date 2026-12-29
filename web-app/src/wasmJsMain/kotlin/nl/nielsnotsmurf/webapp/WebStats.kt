package nl.nielsnotsmurf.webapp

/**
 * Analytics are disabled in Trainer+ so zero external telemetry is sent from the web app.
 * Kept as a clean no-op stub for source compatibility.
 */
object WebStats {
    var enabled: Boolean = false
    fun event(name: String) = Unit
    fun opened() = Unit
}
