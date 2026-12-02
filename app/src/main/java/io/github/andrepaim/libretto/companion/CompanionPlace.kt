package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.fake.FakeCompanion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import libretto.core.EditionVersion
import libretto.core.Position

/**
 * The stand-in companion of a container made without the real one (the JVM and device tests'
 * default): [FakeCompanion], limited by the stored text place of this edition. This is the
 * stand-in's limit only (the text place, P1); [AppCompanion] has core compute P36.
 */
object CompanionPlace {
    /** Words of the place's opening that the limit line shows. */
    const val OPENING_WORDS = 6

    /** The text place of [position] in [edition] as a limit, or null when there is none. */
    fun limitOf(position: Position?, edition: EditionVersion?): Limit? {
        val t = position?.text ?: return null
        if (edition == null || t.edition != edition) return null
        val words = t.quote.opening.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val opening = if (words.size <= OPENING_WORDS) words.joinToString(" ") else words.take(OPENING_WORDS).joinToString(" ") + "…"
        return Limit.TextPlace(t.sentence, t.chapter?.title, opening)
    }

    fun standIn(books: BookRepository, positions: PositionStore, scope: CoroutineScope): ReadingCompanion {
        val limit = combine(positions.position, books.rulesBook) { p, b -> limitOf(p, b?.edition?.version) }
            .stateIn(scope, SharingStarted.Eagerly, limitOf(positions.position.value, books.rulesBook.value?.edition?.version))
        val ready = books.book.value as? BookState.Ready
        val noPlace = if (ready?.installed?.edition != null) NoPlace.NOT_STARTED else NoPlace.NO_TEXT
        return FakeCompanion(scope, limit, noPlace = noPlace, bookTitle = ready?.book?.title)
    }
}
