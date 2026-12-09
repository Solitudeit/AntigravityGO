package io.github.agy.app.runtime

/**
 * Snapshot handed to Flutter over the `status` method.
 * Keys must match RuntimeStatus.fromMap on the Dart side.
 */
data class RuntimeStatus(
    val installed: Boolean = false,
    val runtimeVersion: String? = null,
    val abi: String = "",
    val rootfsSize: Long = 0L,
    val running: Boolean = false,
    val agentRunning: Boolean = false,
    val guestHome: String? = null,
    val guestCwd: String? = null
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "installed" to installed,
        "runtimeVersion" to runtimeVersion,
        "abi" to abi,
        "rootfsSize" to rootfsSize,
        "running" to running,
        "agentRunning" to agentRunning,
        "guestHome" to guestHome,
        "guestCwd" to guestCwd
    )
}
