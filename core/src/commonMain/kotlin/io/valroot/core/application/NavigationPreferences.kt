package io.valroot.core.application

/** Portable shortcuts. More stays accessible independently of this preference. */
enum class NavigationDestination {
    PORTFOLIO,
    MARKETS,
    ANALYSIS,
    ACTIVITY,
    ACCOUNTS,
    FAVORITES,
    ALERTS,
}

data class NavigationPreferences(
    val primary: List<NavigationDestination> = DEFAULT_PRIMARY,
) {
    init {
        require(primary.size in MIN_PRIMARY..MAX_PRIMARY && primary.distinct().size == primary.size)
    }

    fun move(
        destination: NavigationDestination,
        step: Int,
    ): NavigationPreferences {
        val index = primary.indexOf(destination)
        val next = index + step
        if (index < 0 || next !in primary.indices) return this
        return copy(primary = primary.toMutableList().apply { add(next, removeAt(index)) })
    }

    fun show(destination: NavigationDestination): NavigationPreferences =
        if (destination in primary || primary.size >= MAX_PRIMARY) this else copy(primary = primary + destination)

    fun hide(destination: NavigationDestination): NavigationPreferences =
        if (destination !in primary || primary.size <= MIN_PRIMARY) this else copy(primary = primary - destination)

    companion object {
        const val MIN_PRIMARY = 2
        const val MAX_PRIMARY = 4

        private val DEFAULT_PRIMARY =
            listOf(NavigationDestination.PORTFOLIO, NavigationDestination.MARKETS, NavigationDestination.ANALYSIS)

        internal fun decode(saved: String?): NavigationPreferences {
            val names = saved?.split(',', limit = MAX_PRIMARY + 1) ?: return NavigationPreferences()
            val primary = names.mapNotNull { name -> NavigationDestination.entries.firstOrNull { it.name == name } }.distinct()
            return if (primary.size in MIN_PRIMARY..MAX_PRIMARY) NavigationPreferences(primary) else NavigationPreferences()
        }
    }
}
