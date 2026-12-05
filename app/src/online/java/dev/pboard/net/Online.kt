package dev.pboard.net

/**
 * Online build (src/online). Network code lives only in this source set; src/main sees it through facades that have
 * the same API in src/offline. See app/build.gradle.kts, "online / offline".
 */
object Online {
    /** This build may use the network at all. */
    const val BUILD = true
}
