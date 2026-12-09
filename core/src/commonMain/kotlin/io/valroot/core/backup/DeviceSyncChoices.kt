package io.valroot.core.backup

import io.valroot.core.storage.sha256

/** A choice applies only to the compared versions of one record. */
data class DeviceSyncConflict(
    val id: String,
    val description: String,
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
    ): Boolean {
        val id = sha256(encode(listOf(identity)) + encode(local) + encode(remote))
        return resolutions[id] ?: false.also { unresolved[id] = DeviceSyncConflict(id, description) }
    }

    private fun encode(row: List<String?>): String =
        row.joinToString(prefix = "${row.size}:", separator = "") { value -> if (value == null) "-1:" else "${value.length}:$value" }
}
