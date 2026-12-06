package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.AppContainer
import io.github.andrepaim.libretto.DefaultAppContainer
import io.github.andrepaim.libretto.ai.Account
import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.ai.AiGateway
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.FilePositionStore
import io.github.andrepaim.libretto.data.InstalledBook
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemorySettings
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import libretto.core.EditionText
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.LocalFile
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.companion.Budget
import org.junit.Assert.fail
import java.io.File

/**
 * The planted-facts book of testdata/companion/ (made by make_book.py: *The Salt Road*, six
 * chapters, an invented word first planted in each) installed as the app's one book, as the build
 * installs a prepared edition, with every audio file on the phone and so linked.
 */
object SaltRoadApp {
    private val dir = File(System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set"), "testdata/companion")
    const val PACK = "90003.edition-pack.json"

    /** The build's assets: the pack, and nothing else (no recording.json). */
    val files = object : PackFiles {
        override fun list() = listOf(PACK)
        override fun read(name: String): String? = if (name == PACK) File(dir, PACK).readText() else null
    }

    val installed: InstalledBook by lazy { ((BundledPack.load(files) as BookState.Ready).installed)!! }
    val edition: EditionText get() = installed.edition!!
    val onPhone: List<LocalFile?> by lazy { installed.files.map { LocalFile(it.sha1, it.sizeBytes) } }

    /** Invented word -> the chapter (1 to 6) it is planted in, from facts.json. */
    val facts: Map<String, Int> by lazy {
        val o = JsonReader.fromString(File(dir, "facts.json").readText()).readValue() as JsonValue.Obj
        (o["facts"] as JsonValue.Obj).fields.mapValues { (it.value as JsonValue.Num).long.toInt() }
    }

    val sentenceIds: List<Int> by lazy { edition.included.sentences.let { s -> (0 until s.size).map { s.id(it) } } }

    val firstAppearance: Map<String, Int> by lazy {
        facts.keys.associateWith { word -> sentenceIds.first { edition.included.sentenceText(it)!!.lowercase().contains(word) } }
    }

    /** The facts that lie after a place at sentence [limit]. */
    fun laterThan(limit: Int): List<String> = firstAppearance.filter { it.value > limit }.keys.sorted()

    fun chapter(title: String): List<Int> = sentenceIds.filter { edition.included.chapterOfSentence(it)?.title == title }

    fun firstWithTitle(prefix: String): String = edition.included.chapters.first { it.title.startsWith(prefix) }.title

    /**
     * The test model: it answers with the invented words it was shown, so a recap made from text
     * holding a later fact carries it into anything that reuses the recap. A recap being built is
     * marked [RECAP], so the screen can be checked never to be given one.
     */
    fun echo(r: FakeGateway.Request): String {
        val seen = facts.keys.filter { r.input.lowercase().contains(it) }.sorted()
        val recap = "Write a recap of the part" in r.instructions || "Combine them into one recap" in r.instructions
        return (if (recap) "$RECAP " else "") + "Seen: ${seen.joinToString(" ")}."
    }

    const val RECAP = "RECAP-BEING-BUILT"

    /** Fails if anything the app added to [requests] holds a fact after [limit]; [userText] (what the person typed or chose) is taken out first. */
    fun assertNothingLater(requests: List<FakeGateway.Request>, limit: Int, what: String, userText: List<String> = emptyList()) {
        val later = laterThan(limit)
        for ((n, r) in requests.withIndex()) {
            var input = r.input
            for (u in userText) input = input.replace(u, "")
            val sent = (r.instructions + "\n" + input).lowercase()
            for (word in later) if (sent.contains(word)) fail("$what at sentence $limit: request $n holds the later fact '$word':\n${r.input}")
        }
    }

    /** Fails if [text] holds a fact after [limit] that is not in [typed] (what the person typed, lower-cased). */
    fun assertNoLaterFactIn(text: String, limit: Int, what: String, typed: String = "") {
        for (word in laterThan(limit)) if (word !in typed && text.lowercase().contains(word)) fail("$what at sentence $limit holds the later fact '$word': $text")
    }
}

/**
 * The app as a process: a [DefaultAppContainer] with the planted-facts book, the real position
 * file and the real companion over [account] and [gateway], its files in [root]. Every
 * dispatcher is the test's; [kill] ends the process as a kill would, and the next [process] is a
 * restart over the same files.
 */
class SaltRoadRig(
    private val test: TestScope,
    private val dispatcher: kotlinx.coroutines.test.TestDispatcher,
    private val root: File,
    val budget: Budget = Budget(1200),
    val account: FakeAccount = FakeAccount(AccountState.SignedIn(FakeAccount.MODELS)),
    val gateway: AiGateway = FakeGateway(pieceDelayMs = 1).also { it.respond = SaltRoadApp::echo },
    /** An account to use instead of [account], such as the real one over a test server. */
    private val otherAccount: Account? = null,
) {
    /** What was sent, when [gateway] is a [FakeGateway]. */
    val requests: List<FakeGateway.Request> get() = (gateway as FakeGateway).requests.toList()

    var accountsMade = 0
    var gatewaysMade = 0
    var companionsMade = 0
    val companionDir get() = File(root, AppCompanion.DIR)

    /** The book's own companion files: recaps and conversation are kept per recording. */
    val recordingDir get() = File(companionDir, SaltRoadApp.installed.recording)

    /** The settings of the installation, kept across [process]es as the settings file is. */
    val settings = InMemorySettings()
    val positionFile get() = File(root, "position.json")

    inner class App(val container: DefaultAppContainer, val player: FakePlayer, private val scope: CoroutineScope) {
        val companion: ReadingCompanion get() = container.companion

        fun kill() = scope.cancel()

        /** "Mark my place here" in the reader, through the rules, as the reader does. */
        suspend fun markPlace(sentence: Int) {
            val book = container.books.rulesBook.value!!
            val o = PositionRules.markPlace(container.positions.position.value ?: Position(), book, sentence, test.testScheduler.currentTime, playing = false)
            container.positions.save(o.position)
            test.advanceUntilIdle()
        }
    }

    fun process(): App {
        val scope = CoroutineScope(test.coroutineContext + Job())
        val player = FakePlayer()
        val factory = AppCompanion.factory(companionDir, dispatcher, report = {}, budget = budget, compute = dispatcher, clock = { test.testScheduler.currentTime })
        val container = DefaultAppContainer(
            BookSource.once(SaltRoadApp.files, dispatcher), scope,
            positions = FilePositionStore(positionFile, dispatcher, scope, report = { error("reported: $it") }),
            player = player,
            downloads = SimulatedDownloads(scope, onPhone = SaltRoadApp.onPhone),
            io = dispatcher,
            clock = { test.testScheduler.currentTime },
            settings = settings,
            account = { accountsMade++; otherAccount ?: account },
            ai = { gatewaysMade++; gateway },
            companion = { c: AppContainer, s: CoroutineScope -> companionsMade++; factory(c, s) },
        )
        test.advanceUntilIdle()
        return App(container, player, scope)
    }
}

/**
 * The conversation as the Ask page shows it: the companion works it out only while someone shows
 * it, so this follows it for a moment, as the page would, and reads it.
 */
fun TestScope.shown(c: ReadingCompanion): List<Exchange> {
    val page = launch { c.conversation.collect {} }
    advanceUntilIdle()
    return c.conversation.value.also { page.cancel() }
}

/** Every state of an answer, to its end. */
suspend fun Flow<Answer>.states(): List<Answer> = toList()
