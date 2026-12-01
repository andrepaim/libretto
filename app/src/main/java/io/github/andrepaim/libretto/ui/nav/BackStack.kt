package io.github.andrepaim.libretto.ui.nav

/** The four screens of this build. Phase 2 has no catalog, search or companion. */
enum class Screen { Home, Book, Player, Reader }

/**
 * Where the person is and how Back unwinds. Home is always the root; opening a screen that is
 * already in the stack returns to it instead of stacking a second copy.
 */
class BackStack private constructor(initial: List<Screen>) {
    constructor() : this(listOf(Screen.Home))

    private val stack = initial.toMutableList()

    val entries: List<Screen> get() = stack.toList()
    val current: Screen get() = stack.last()

    fun open(screen: Screen) {
        val at = stack.indexOf(screen)
        if (at >= 0) {
            while (stack.size > at + 1) stack.removeAt(stack.lastIndex)
        } else {
            stack += screen
        }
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
