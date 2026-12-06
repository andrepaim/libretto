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

    @Test fun theConversationKeepsASaltedOwnerAndAClaimForgetsTheTurnsBefore() {
        val salt = ConversationOwner.newSalt()
        val a = ConversationOwner.of(salt, "subject-a")
        assertEquals(a, ConversationOwner.of(salt, "subject-a"))
        assertTrue("the subject itself is not kept", !a.toString().contains("subject-a"))
        assertTrue(a != ConversationOwner.of(salt, "subject-b"))
        assertTrue("another salt, another record", a != ConversationOwner.of(ConversationOwner.newSalt(), "subject-a"))

        val saved = ArrayList<String>()
        lateinit var store: InMemoryConversationStore
        store = InMemoryConversationStore(owner = a) { all -> saved += ConversationJson.encode(all, store.owner) }
        store.add(Turn(e, 4, "Mine?", "Yes.", 1))
        val text = saved.last()
        assertTrue(text, text.startsWith("{\"libretto_conversation\":3,\"owner\":{\"salt\":\"$salt\",\"sha256\":\"${a.sha256}\"},\"turns\":["))
        assertEquals(ConversationJson.Decoded.Ok(store.all(), a), ConversationJson.decode(text))
        val b = ConversationOwner.of(ConversationOwner.newSalt(), "subject-b")
        store.claim(b)
        assertTrue(store.isEmpty())
        assertEquals(ConversationJson.Decoded.Ok(emptyList(), b), ConversationJson.decode(saved.last()))
        // Files of versions 1 and 2 have no owner; an owner in them is damage, as is a bad one in version 3.
        assertEquals(null, (ConversationJson.decode("""{"libretto_conversation":2,"turns":[]}""") as ConversationJson.Decoded.Ok).owner)
        assertEquals(StoreReason.DAMAGED, (ConversationJson.decode("""{"libretto_conversation":2,"owner":{"salt":"$salt","sha256":"${a.sha256}"},"turns":[]}""") as ConversationJson.Decoded.Refused).reason)
        assertEquals(StoreReason.DAMAGED, (ConversationJson.decode("""{"libretto_conversation":3,"owner":{"salt":"xyz","sha256":"${a.sha256}"},"turns":[]}""") as ConversationJson.Decoded.Refused).reason)
        assertEquals(StoreReason.DAMAGED, (ConversationJson.decode("""{"libretto_conversation":3,"owner":"subject-a","turns":[]}""") as ConversationJson.Decoded.Refused).reason)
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
    @Test fun theLastSnapshotHandedOnIsTheLatestEvenWhenChangesOverlap() {
        fun <S> overlap(make: ((List<String>) -> Unit) -> S, change: S.(Int) -> Unit, all: S.() -> List<String>) {
            val firstTaken = CountDownLatch(1)
            val release = CountDownLatch(1)
            val handed = java.util.Collections.synchronizedList(ArrayList<List<String>>())
            val store = make { snapshot ->
                if (Thread.currentThread().name == "first") {
                    firstTaken.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
                handed += snapshot
            }
            val first = thread(name = "first") { store.change(1) }
            check(firstTaken.await(10, TimeUnit.SECONDS))
            // The second change runs while the first one's snapshot is held back: it either
            // finishes (and hands on its newer snapshot first) or waits for the first.
            val second = thread(name = "second") { store.change(2) }
            val until = System.nanoTime() + 5_000_000_000L
            while (second.state != Thread.State.TERMINATED && second.state != Thread.State.BLOCKED && System.nanoTime() < until) Thread.sleep(5)
            release.countDown()
            first.join(); second.join()
            assertEquals(listOf("1", "2"), store.all())
            assertEquals("the last state handed on to be saved", listOf("1", "2"), handed.last())
        }
        overlap({ hand -> InMemoryConversationStore(onChange = { all -> hand(all.map { it.question }) }) }, { add(Turn(e, it, "$it", "a", it.toLong())) }, { all().map { it.question } })
        overlap({ hand -> InMemoryRecapStore(onChange = { all -> hand(all.map { it.text }) }) }, { put(Recap(e, Recap.Kind.PART, it, it, "$it")) }, { all().map { it.text } })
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
