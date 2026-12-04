package libretto.core.companion

import libretto.core.EditionVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The stored recaps and conversation: in memory, and the JSON the app keeps in files. */
class StoresTest {
    private val e = EditionVersion("e".repeat(64), "0.3.0")
    private val e2 = EditionVersion("f".repeat(64), "0.3.0")

    @Test fun recapsRoundTripAndAreKeptPerEdition() {
        val saved = ArrayList<String>()
        val store = InMemoryRecapStore(onChange = { saved += RecapsJson.encode(it) })
        store.put(Recap(e, Recap.Kind.PART, 3, 9, "Quenneth finds a compass.\n“Vellisandre”"))
        store.put(Recap(e, Recap.Kind.STORY, 0, 9, "So far: a compass."))
        store.put(Recap(e2, Recap.Kind.PART, 3, 9, "Another edition."))
        // The same edition, kind and range replaces the earlier recap.
        store.put(Recap(e, Recap.Kind.PART, 3, 9, "Quenneth finds a brass compass."))
        assertEquals(listOf("Quenneth finds a brass compass.", "So far: a compass."), store.recaps(e).map { it.text }.sorted())
        assertEquals(4, saved.size)
        val decoded = RecapsJson.decode(saved.last()) as RecapsJson.Decoded.Ok
        assertEquals(store.all().toSet(), decoded.recaps.toSet())
        assertEquals("the same recaps give the same text", saved.last(), RecapsJson.encode(decoded.recaps.reversed()))
        val again = InMemoryRecapStore(decoded.recaps)
        assertEquals(store.recaps(e).toSet(), again.recaps(e).toSet())
    }

    @Test fun conversationRoundTrips() {
        val store = InMemoryConversationStore()
        store.add(Turn(e, 12, "Who keeps the inn?", "Morvagh, so far.", 1_000))
        store.add(Turn(e, 4, "Where is the ferry?", "On the brown river.", 2_000))
        store.add(Turn(e2, 4, "Elsewhere?", "Yes.", 3_000))
        assertEquals(listOf(12, 4), store.turns(e).map { it.limit })
        val text = ConversationJson.encode(store.all())
        val decoded = ConversationJson.decode(text) as ConversationJson.Decoded.Ok
        assertEquals(store.all(), decoded.turns)
        store.clear(e)
        assertEquals(emptyList<Turn>(), store.turns(e))
        assertEquals(1, store.all().size)
    }

    @Test fun damagedOrUnknownFilesAreRefusedWithAReason() {
        assertEquals(StoreReason.NOT_JSON, (RecapsJson.decode("{") as RecapsJson.Decoded.Refused).reason)
        assertEquals(StoreReason.WRONG_KIND, (RecapsJson.decode("""{"libretto_conversation":1,"turns":[]}""") as RecapsJson.Decoded.Refused).reason)
        assertEquals(StoreReason.UNKNOWN_VERSION, (RecapsJson.decode("""{"libretto_recaps":3,"recaps":[]}""") as RecapsJson.Decoded.Refused).reason)
        val bad = """{"libretto_recaps":1,"recaps":[{"edition":{"text_sha256":"${"e".repeat(64)}","importer":"0.3.0"},"kind":"part","from":9,"to":3,"text":"x"}]}"""
        val refused = RecapsJson.decode(bad) as RecapsJson.Decoded.Refused
        assertEquals(StoreReason.DAMAGED, refused.reason)
        assertTrue(refused.message, refused.message.contains("from"))
        assertEquals(StoreReason.DAMAGED, (ConversationJson.decode("""{"libretto_conversation":1,"turns":[{"limit":1}]}""") as ConversationJson.Decoded.Refused).reason)
        assertEquals(RecapsJson.Decoded.Ok(emptyList()), RecapsJson.decode(RecapsJson.encode(emptyList())))
    }

    /**
     * Two changes on two threads: the first one's snapshot is held back before it is handed on.
     * What the store hands on last (what the app saves and shows) must be the latest state.
     */
    @Ignore("issue pending: concurrent store changes can save an older snapshot last")
    @Test fun theLastSnapshotHandedOnIsTheLatestEvenWhenChangesOverlap() {
        val firstTaken = CountDownLatch(1)
        val secondDone = CountDownLatch(1)
        val handed = java.util.Collections.synchronizedList(ArrayList<List<String>>())
        val store = InMemoryConversationStore(onChange = { all ->
            if (Thread.currentThread().name == "first") {
                firstTaken.countDown()
                check(secondDone.await(10, TimeUnit.SECONDS))
            }
            handed += all.map { it.question }
        })
        val first = thread(name = "first") { store.add(Turn(e, 1, "A", "a", 1)) }
        check(firstTaken.await(10, TimeUnit.SECONDS))
        thread(name = "second") { store.add(Turn(e, 2, "B", "b", 2)) }.join()
        secondDone.countDown()
        first.join()
        assertEquals(listOf("A", "B"), store.all().map { it.question })
        assertEquals("the last state handed on to be saved", listOf("A", "B"), handed.last())
    }

    /** An answer that came back empty (a refusal, or nothing written) is not kept as the recap of a piece. */
    @Ignore("issue pending: a refusal or an empty answer is stored as a recap")
    @Test fun anEmptyAnswerIsNotStoredAsARecap() {
        val recaps = InMemoryRecapStore()
        val empty = Completer { instructions, _, _ -> if ("Write a recap of the part" in instructions) "" else "The story so far." }
        val book = SaltRoad.cut(SaltRoad.chapterSentences("CHAPTER III. The Bridge").last())
        runCatching { runSync { CompanionDriver(empty, recaps, InMemoryConversationStore(), Budget(1200)).storySoFar(book) } }
        assertEquals("recaps stored with no text", emptyList<Recap>(), recaps.all().filter { it.text.isBlank() })
    }
}
