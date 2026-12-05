package dev.pboard.net

/** Offline build (src/offline): no network permission and no network code. Same API as src/online. */
object Online {
    /** This build may use the network at all. */
    const val BUILD = false
}
