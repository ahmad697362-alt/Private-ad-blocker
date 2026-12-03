package app.pwhs.blockads.update

import kotlinx.serialization.Serializable

/**
 * The current release, as the panel stores it (string field "json" of Firestore document
 * config/update).
 */
@Serializable
data class PanelRelease(
    val versionCode: Int = 0,
    val versionName: String = "",
    val notes: String = "",
    val force: Boolean = false,
    val apks: Map<String, PanelApk> = emptyMap(),
)

@Serializable
data class PanelApk(
    val url: String,
    val size: Long = 0L,
)
