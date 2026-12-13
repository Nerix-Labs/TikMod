package com.mts.tikmod.model

/**
 * How one hook did on this TikTok start.
 *
 * [success] stays for older readers; [state] is the honest answer: a hook that went in but whose targets were only
 * partly found is [PARTIAL], one with none of them is [FAILED]. [missing] names what wasn't found, so a TikTok update
 * that renamed something shows up as "Playback speed: player not found" instead of a green tick.
 */
data class HookStatus(
    val name: String,
    val success: Boolean = false,
    val error: String? = null,
    val foundClass: String? = null,
    val state: String = if (success) OK else FAILED,
    val found: List<String> = emptyList(),
    val missing: List<String> = emptyList()
) {
    companion object {
        const val OK = "ok"
        const val PARTIAL = "partial"
        const val FAILED = "failed"
        /** Turned off in the settings, so not installed (not a problem). */
        const val OFF = "off"
        /** Left out by the crash guard or the remote config for this TikTok version. */
        const val DISABLED = "disabled"
    }
}
