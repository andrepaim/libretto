package io.github.andrepaim.libretto.ui.bookmarks

import io.github.andrepaim.libretto.reader.TestPacks
import libretto.core.AudioFileState
import libretto.core.Book
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookmarkTest {
    @get:Rule val folder = TemporaryFolder()
    private val book = TestPacks.lantern
    private val rules = TestPacks.rules(book, 2)
    private val target = requireNotNull(BookmarkTarget.listening(rules, 1, 16_125))

    @Test fun audioKeepsExactTimeWhileReadingStartsAtTheSentence() {
        assertEquals(6, target.sentence)
        assertEquals(16_125L, target.audio?.ms)
        val text = requireNotNull(BookmarkTarget.reading(rules, 6))
        assertEquals(15_000L, text.audio?.ms)
        assertEquals(1, text.audio?.file)
        assertNull(BookmarkTarget.reading(rules, 99999))
        assertNull(BookmarkTarget.listening(rules, -1, 10))
        assertNull(BookmarkTarget.listening(rules, 1, -100))
        assertNull(BookmarkTarget.listening(rules, 0, 100)?.sentence)
    }

    @Test fun noGuessingAcrossUnlinkedAudioAndDifferentEditions() {
        val streamed = TestPacks.rules(book, 0)
        val audioOnly = requireNotNull(BookmarkTarget.listening(streamed, 1, 16_125))
        assertNull(audioOnly.sentence)
        assertEquals(6, audioOnly.resolve(rules)?.sentence)
        val textOnly = requireNotNull(BookmarkTarget.reading(streamed, 6))
        assertNull(textOnly.audio)
        assertEquals(15_000L, textOnly.resolve(rules)?.audio?.ms)
        val replaced = Book(rules.recording, List(2) { AudioFileState("different", true) }, rules.timeline, rules.edition)
        assertNull(audioOnly.resolve(replaced))
        assertNull(target.resolve(replaced)?.audio)
        assertEquals(6, target.resolve(replaced)?.sentence)
        assertNull(target.resolve(TestPacks.rules(TestPacks.bell, 1)))
    }

    @Test fun newestFirstEditAndRemovePersistOnlyForThisRecording() {
        fun open() = BookmarkStore(folder.root, rules.recording)
        val first = Bookmark(target = target, note = "A line\n“quoted” 🪶")
        val second = Bookmark(target = requireNotNull(BookmarkTarget.reading(rules, 0)), note = "")
        assertEquals(listOf(first), open().save(first))
        assertEquals(listOf(second, first), open().save(second))
        assertEquals(listOf(second, first), open().load())
        assertTrue(BookmarkStore(folder.root, "another").load().isEmpty())
        val edit = first.copy(note = "Update")
        assertEquals(listOf(second, edit), open().save(edit))
        open().remove(first.id)
        assertEquals(listOf(second), open().load())
    }

    @Test fun corruptDataIsPreservedAndCannotBeOverwritten() {
        val store = BookmarkStore(folder.root, rules.recording)
        store.save(Bookmark(target = target, note = ""))
        val file = folder.root.walk().single(File::isFile)
        file.writeText("{damaged")
        assertTrue(runCatching { store.load() }.isFailure)
        assertTrue(runCatching { store.save(Bookmark(target = target, note = "new")) }.isFailure)
        assertEquals("{damaged", file.readText())
    }
}
