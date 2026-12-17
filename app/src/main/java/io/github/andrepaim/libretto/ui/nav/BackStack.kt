package io.github.andrepaim.libretto.ui.nav

/**
 * The screens. Home, Search and My books are the tabs of the bottom bar; the others open over
 * them. Work is a work and its recordings: the one book page, the build's own recording included.
 */
enum class Screen {
    Home, Player, Reader, Search, MyBooks, Work,

    /** The transcript page of a recording without read-along: opened from the player as the reader is. */
    Transcript, Settings, Characters;

    val isTab: Boolean get() = this == Home || this == Search || this == MyBooks
}

/**
 * Where the person is and how Back unwinds. Home is always the root; opening a screen that is
 * already in the stack returns to it instead of stacking a second copy. A tab replaces what was
 * over Home, so Back from Search or My books returns Home.
 */
class BackStack private constructor(initial: List<Screen>) {
    constructor() : this(listOf(Screen.Home))

    private val stack = initial.toMutableList()

    val entries: List<Screen> get() = stack.toList()
    val current: Screen get() = stack.last()

    /** The tab the screens on top were opened from. */
    val tab: Screen get() = stack.lastOrNull { it.isTab } ?: Screen.Home

    fun open(screen: Screen) {
        val at = stack.indexOf(screen)
        if (at >= 0) {
            while (stack.size > at + 1) stack.removeAt(stack.lastIndex)
        } else {
            stack += screen
        }
    }

    /** The bottom bar: [screen] alone over Home (or Home itself). */
    fun tab(screen: Screen) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (screen != Screen.Home) stack += screen
    }

    /** False at Home: the system then handles Back, which leaves the app. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    fun save(): List<String> = stack.map { it.name }

    companion object {
        fun restore(saved: List<String>): BackStack {
            val screens = saved.map { name -> Screen.entries.firstOrNull { it.name == name } ?: return BackStack() }
            val valid = screens.firstOrNull() == Screen.Home && screens.distinct().size == screens.size
            return if (valid) BackStack(screens) else BackStack()
        }
    }
}
