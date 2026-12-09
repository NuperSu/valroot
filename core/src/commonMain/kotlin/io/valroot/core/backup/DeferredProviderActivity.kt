package io.valroot.core.backup

internal data class DeferredProviderActivity(
    val id: String,
    val resolveWithoutReplay: () -> Unit,
)
