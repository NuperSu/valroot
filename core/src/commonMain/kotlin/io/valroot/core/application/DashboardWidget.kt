package io.valroot.core.application

enum class AssetSort { VALUE, NAME }

data class AssetListPreference(
    val sort: AssetSort = AssetSort.VALUE,
    val hideEmpty: Boolean = true,
    /** Dust under one unit of the display currency is hidden unless the user shows it. */
    val hideSmall: Boolean = true,
)
