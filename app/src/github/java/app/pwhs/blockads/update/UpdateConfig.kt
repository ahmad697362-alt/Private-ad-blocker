package app.pwhs.blockads.update

object UpdateConfig {
    /**
     * Every release in the public Saaf-releases repo carries an update.json (made by the build
     * workflow). "latest/download" always points to the newest release. This is a plain file
     * download, not the GitHub API, so it is not rate limited.
     */
    const val UPDATE_API_URL =
        "https://github.com/ahmad697362-alt/Saaf-releases/releases/latest/download/update.json"

    val isConfigured: Boolean = true
}
