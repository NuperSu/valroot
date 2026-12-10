package io.valroot.core.backup

import io.valroot.core.storage.sha256

/** A choice applies only to the compared versions of one record. Preview values must be user-safe summaries. */
data class DeviceSyncConflict(
    val id: String,
    val description: String,
    val localPreview: List<Pair<String, String>> = emptyList(),
    val remotePreview: List<Pair<String, String>> = emptyList(),
)

internal class DeviceSyncChoices(
    private val resolutions: Map<String, Boolean>,
) {
    private val unresolved = linkedMapOf<String, DeviceSyncConflict>()
    val conflicts: List<DeviceSyncConflict> get() = unresolved.values.toList()

    fun preferPeer(
        identity: String,
        description: String,
        local: List<String?>,
        remote: List<String?>,
        localPreview: List<Pair<String, String>> = emptyList(),
        remotePreview: List<Pair<String, String>> = emptyList(),
    ): Boolean {
        val id = sha256(encode(listOf(identity)) + encode(local) + encode(remote))
        return resolutions[id] ?: false.also {
            val removed = listOf("Record" to "Removed")
            unresolved[id] =
                DeviceSyncConflict(
                    id,
                    description,
                    if (local.isEmpty()) removed else localPreview,
                    if (remote.isEmpty()) removed else remotePreview,
                )
        }
    }

    private fun encode(row: List<String?>): String =
        row.joinToString(prefix = "${row.size}:", separator = "") { value -> if (value == null) "-1:" else "${value.length}:$value" }
}
