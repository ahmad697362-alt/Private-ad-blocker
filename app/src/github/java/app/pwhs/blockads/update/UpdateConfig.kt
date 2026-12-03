package app.pwhs.blockads.update

object UpdateConfig {
    /**
     * Firebase project id of the update panel (Firebase console -> Project settings -> General).
     * Replace CHANGE-ME with it, e.g. "saaf-panel".
     */
    const val FIREBASE_PROJECT_ID = "CHANGE-ME"

    /**
     * The panel publishes the current release to the Firestore document config/update.
     * The app reads it over the public REST endpoint (no login, no SDK).
     */
    const val UPDATE_API_URL =
        "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/(default)/documents/config/update"

    val isConfigured: Boolean
        get() = FIREBASE_PROJECT_ID.isNotBlank() && !FIREBASE_PROJECT_ID.startsWith("CHANGE")
}
