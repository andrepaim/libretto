package libretto.core.companion

import libretto.core.AudioFileState
import libretto.core.AudioPlace
import libretto.core.Book
import libretto.core.Position
import org.junit.Assert.*
import org.junit.Test

class CharacterIndexTest {
    @Test fun wardIntroductionsAreLinkedAsTheyAreRead() {
        val names = CharacterNames()
        val lines = listOf(
            "The porter, Nikita, an old soldier wearing rusty good-conduct stripes, is always lying on the litter.",
            "This is the Jew Moiseika, an imbecile, who went crazy twenty years ago.",
            "He was dominated by Gromov, his neighbour on the right hand.",
            "Ivan Dmitritch Gromov, a man of thirty-three, suffers from the mania of persecution.",
        )
        val expected = listOf("Nikita", "Moiseika", "Gromov", "Ivan Dmitritch Gromov")
        val snapshots = lines.mapIndexed { id, line ->
            names.add(id, line)
            names.snapshot(id)
        }
        for ((id, index) in snapshots.withIndex()) {
            val line = lines[id]
            assertEquals(listOf(expected[id]), index.links(id, line).map { line.substring(it.range) })
        }
        assertEquals(expected.take(3), snapshots[2].people.map { it.name })
        assertTrue(snapshots[2].links(3, lines[3]).isEmpty())
        val ivan = snapshots.last().people.last()
        assertEquals(listOf("Gromov"), ivan.aliases)
        assertEquals(2, ivan.first)
        assertEquals(2, ivan.mentions)
    }

    @Test fun shortFormsAndMedicalTitlesFollowOnlyUniqueFullNames() {
        val names = CharacterNames()
        names.add(1, "Doctor Andrey Yefimitch arrived.")
        names.add(2, "Andrey Yefimitch waited.")
        names.add(3, "Dr. Andrey Yefimitch Ragin entered.")
        names.add(4, "Dr. Ragin nodded.")
        val doctor = names.snapshot(4).people.single()
        assertEquals("Dr. Andrey Yefimitch Ragin", doctor.name)
        assertEquals(1, doctor.first)
        assertEquals(4, doctor.mentions)
        names.add(5, "Dr. Andrey Yefimitch Petrov entered.")
        val later = names.snapshot(5)
        assertEquals(2, later.people.size)
        assertTrue(later.links(2, "Andrey Yefimitch waited.").isEmpty())
        assertEquals(2, later.people.first { it.name.endsWith("Ragin") }.mentions)
    }

    @Test fun repeatedNamesNeedEvidenceAndDescriptorsAreNotPeople() {
        val names = CharacterNames()
        names.add(1, "Others said they wanted the Swedish 'Polar Star.'")
        names.add(2, "They went to London, a city on the river.")
        names.add(3, "They went to London again.")
        names.add(4, "The porter, a man of forty, rang the bell.")
        names.add(5, "He saw the Jew's coat and the Jew's shoes.")
        assertTrue(names.snapshot(5).people.isEmpty())
        names.add(6, "They watched Lena carry the books.")
        names.add(7, "Lena put them on her desk.")
        assertEquals("Lena", names.snapshot(7).people.single().name)
    }

    @Test fun namesAndAliasesUseOnlyEvidenceSoFar() {
        val names = CharacterNames()
        names.add(10, "Rodion Raskolnikov smiled.")
        names.add(11, "Raskolnikov turned to Rodion’s friend.")
        val before = names.snapshot(11)
        names.add(12, "Rodion Raskolnikov, also known as Rodya, left.")
        names.add(13, "Rodya said nothing.")
        val index = names.snapshot(13)
        val person = index.people.single()
        assertEquals("Rodion Raskolnikov", person.name)
        assertEquals(setOf("Raskolnikov", "Rodion", "Rodya"), person.aliases.toSet())
        assertEquals(6, person.mentions)
        assertEquals(10, person.first)
        assertFalse("Rodya" in before.people.single().aliases)
        assertTrue(before.links(12, "Raskolnikov").isEmpty())
        val line = "“Rodion’s friend,” said Rodya."
        assertEquals(listOf("Rodion", "Rodya"), index.links(13, line).map { line.substring(it.range) })
    }

    @Test fun sharedSurnamesNeverJoinDifferentCharacters() {
        val names = CharacterNames()
        names.add(0, "Anna Reed asked Peter Reed about the letter.")
        names.add(1, "Reed answered.")
        val index = names.snapshot(1)
        assertEquals(listOf("Anna Reed", "Peter Reed"), index.people.map { it.name })
        assertTrue(index.links(1, "Reed answered.").isEmpty())
    }

    @Test fun introductionsAndNicknamesKeepTheFirstAppearance() {
        val names = CharacterNames()
        names.add(0, "Alice waited for the bus.")
        assertEquals("Alice", names.snapshot(0).people.single().name)
        names.add(1, "Eleanor Reed, called Nell, was her closest friend.")
        names.add(2, "Nell called Alice.")
        names.add(3, "Somebody spoke. Everything turned dark.")
        val people = names.snapshot(3).people
        assertEquals(listOf("Alice", "Eleanor Reed"), people.map { it.name })
        assertEquals(listOf("Nell"), people.last().aliases)
        assertEquals(3, people.last().mentions)
    }

    @Test fun repeatedFullNamesAlsoDisambiguateSurnames() {
        val names = CharacterNames()
        names.add(0, "Anna Reed smiled.")
        names.add(1, "Reed left.")
        names.add(2, "Peter Reed was absent.")
        names.add(3, "Peter Reed was ill.")
        val index = names.snapshot(3)
        assertEquals(listOf("Anna Reed", "Peter Reed"), index.people.map { it.name })
        assertTrue(index.links(1, "Reed left.").isEmpty())
    }

    @Test fun dialogueAndTitlesAreStrongerThanCapitalization() {
        val names = CharacterNames()
        names.add(0, "Nobody knew. Suddenly the room fell quiet.")
        names.add(1, "They travelled to London on Monday.")
        names.add(2, "They returned to London on Monday.")
        names.add(3, "“Come here,” said Élodie to Mr. O’Neil.")
        names.add(4, "“Yes,” Jean-Luc replied.")
        assertEquals(listOf("Élodie", "Mr. O’Neil", "Jean-Luc"), names.snapshot(4).people.map { it.name })
    }

    @Test fun placesAndCommonWordsAreNotPeopleEvenWhenRepeated() {
        val names = CharacterNames()
        repeat(3) {
            names.add(it, "The visitors were English and came from Europe.")
            names.add(it, "She opened the Petersburg News on Gorohovy Street.")
            names.add(it, "“Come on,” he said. “Don’t worry!”")
        }
        assertEquals(emptyList<BookCharacter>(), names.snapshot(3).people)
    }

    @Test fun aRewindRemovesPeopleAndAnUnrelatedRecordingShowsNothing() {
        val tracker = CharacterTracker(SaltRoad.book)
        fun at(i: Int) = Position(recording = SaltRoad.book.recording, text = SaltRoad.edition.place(i))
        assertTrue(tracker.at(at(5)).people.any { it.name == "Quenneth" })
        assertEquals(emptyList<BookCharacter>(), tracker.at(at(4)).people)
        assertTrue(tracker.at(at(5).copy(recording = "other")).people.isEmpty())
        assertTrue(tracker.at(null).people.isEmpty())
    }

    @Test fun onlyCompletedPhrasesFromMatchingAudioCount() {
        val id = LanternFerry.RECORDING
        val sha = LanternFerry.audio(0).sha1!!
        val tracker = CharacterTracker(Book(id, listOf(AudioFileState(sha, true))), LanternFerry.transcript())
        fun at(ms: Long, hash: String = sha) = tracker.at(Position(id, AudioPlace(id, 0, hash, ms)))
        val end = LanternFerry.end(8)
        assertEquals(emptyList<BookCharacter>(), at(end - 1).people)
        val person = at(end).people.single()
        assertEquals("Tobias Brindlecove", person.name)
        assertEquals(PhraseIds.of(0, 8), person.first)
        assertTrue(at(end, "different").people.isEmpty())
        assertEquals(emptyList<BookCharacter>(), at(end - 1).people)
    }
}
