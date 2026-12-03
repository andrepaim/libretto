package io.github.andrepaim.libretto

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.catalog.AssetCatalogs
import io.github.andrepaim.libretto.companion.AppCompanion
import io.github.andrepaim.libretto.data.AppSettings
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.playback.ServicePlayer
import io.github.andrepaim.libretto.recordings.AppLibrary
import io.github.andrepaim.libretto.recordings.ShelfLibrary
import io.github.andrepaim.libretto.transcripts.AppTranscripts
import kotlinx.coroutines.Dispatchers
import libretto.core.catalog.CatalogKeeper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Not a check: the walkthrough recorded for docs/demos/tour.mp4 (and its screenshots), run by
 * `python -m libretto_tools.docs_tour capture`, which puts the audio and the speech model on the
 * emulator first and pulls what this writes. It runs only when asked (`-e docsTour true`) and only
 * on an emulator.
 *
 * The app is the real one, wired as [DefaultAppContainer.forApp] wires it (the catalog the build
 * carries, the shelf, the downloads, the player, the transcripts made on the phone, the companion),
 * except for the ChatGPT account and the requests to it: a [FakeAccount] that says it is signed in
 * and a [FakeGateway] that sends nothing anywhere and answers with [EXAMPLE_ANSWER]. So no account
 * is used and nothing is sent to OpenAI; the companion's request is still built by the app from the
 * book up to the place, and the walkthrough checks that it stops there.
 *
 * Shots, each its own screen recording (screenrecord, run through the shell), with the moments
 * the renderer cuts at written to `tour/marks.json` in the app's external files folder:
 * `find` (Home, Search, the book page), `read` (Read along with the prepared book), `ask` (the
 * companion in the reader) and `transcript` (Make transcript for the other reader's recording,
 * then its transcript following the voice). Taps are real touches through Android's input, so the
 * app sees them as a finger's. The test rule's clock is run in step with real time ([realTime]).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DocsTourWalkthrough {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instrumentation.uiAutomation
    private val app get() = ApplicationProvider.getApplicationContext<LibrettoApplication>()
    private val folder by lazy { File(instrumentation.targetContext.getExternalFilesDir(null), "tour").apply { deleteRecursively(); mkdirs() } }
    private val marks = JSONObject()
    private val wait = 60_000L

    private lateinit var container: DefaultAppContainer
    /**
     * The question gets [EXAMPLE_ANSWER]; any other request (the app first asks for a recap of the
     * pages before the current chapter, which is not shown) gets the gateway's own stand-in words.
     */
    private val gateway = FakeGateway(pieceDelayMs = 50).also {
        it.respond = { r -> if ("== The reader's question ==" in r.input) EXAMPLE_ANSWER else FakeGateway.standInAnswer(r.input) }
    }

    @Test fun tour() {
        assumeTrue("pass -e docsTour true to record the tour", InstrumentationRegistry.getArguments().getString("docsTour") == "true")
        assertEquals("the tour is recorded on an emulator only", "1", shell("getprop ro.kernel.qemu").trim())
        shell("mkdir -p $RAW")
        TestContainers.grantNotifications()
        install()
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasTestTag("home"), wait)
            realTime()
            try {
                prepare()
                find()
                read()
                ask()
                transcript()
            } catch (e: Throwable) {
                screenshot("failure")
                throw e
            }
            container.player.pause()
        }
        pumping = false
        File(folder, "marks.json").writeText(marks.toString(2))
    }

    @Volatile private var pumping = false

    /**
     * The test rule drives the app's frames by its own clock, which would stand still while the
     * walkthrough holds a screen for the recording. So its clock is advanced here in step with
     * real time, frame by frame, and the screen moves as it does in a person's hands.
     */
    private fun realTime() {
        compose.mainClock.autoAdvance = false
        pumping = true
        Thread {
            val start = SystemClock.uptimeMillis()
            var frames = 0L
            while (pumping) {
                val due = (SystemClock.uptimeMillis() - start) / 16
                while (frames < due && pumping) {
                    runCatching { compose.mainClock.advanceTimeByFrame() }.onFailure { if (frames % 600 == 0L) Log.w("LibrettoTour", "clock: $it") }
                    frames++
                }
                Thread.sleep(8)
            }
        }.apply { isDaemon = true; name = "tour-clock" }.start()
    }

    /** As [DefaultAppContainer.forApp], with the stand-in account and gateway. */
    private fun install() {
        val library = AppLibrary.get(app)
        val transcripts = AppTranscripts.get(app)
        val companionDir = File(app.filesDir, "companion-docs-tour").apply { deleteRecursively() }
        container = DefaultAppContainer(
            recordings = library.library,
            scope = library.scope,
            player = ServicePlayer(app),
            settings = AppSettings.get(app),
            account = { FakeAccount(AccountState.SignedIn(FakeAccount.MODELS)) },
            ai = { gateway },
            companion = AppCompanion.factory(companionDir, Dispatchers.IO, report = { Log.w("Libretto", it) }),
            catalog = DefaultAppContainer.catalogOnPhone(CatalogKeeper(File(app.filesDir, DefaultAppContainer.CATALOG_DIR)), AssetCatalogs(app.assets), report = { Log.i("Libretto", it) }),
            library = { c, s -> ShelfLibrary(s, c.recordings, c.catalog, freeBytes = { app.filesDir.usableSpace }, afterOpen = c::afterOpen) },
            transcripts = { _, _ -> transcripts.queue },
            speech = { _, _ -> transcripts.work },
            front = { transcripts.appInFront(app) },
        )
        app.container = container
    }

    /**
     * Not recorded: the catalog of every recording taken in, the other reader's recording added to
     * My books (its audio was put on the phone beforehand), and the place in the prepared book set
     * at the second paragraph of chapter I ("A capital idea!") with Play from here.
     */
    private fun prepare() {
        val until = SystemClock.elapsedRealtime() + 300_000
        while (container.catalog.state.value.recordings < 20_000) {
            check(SystemClock.elapsedRealtime() < until) { "the catalog of every recording was not taken in" }
            Thread.sleep(500)
        }
        // Real touches here too: the test rule's own clicks are timed by its clock, which this walkthrough runs by hand.
        tap(hasTestTag("nav-Search"))
        tap(hasTestTag("search-field"))
        compose.onNode(hasTestTag("search-field")).performTextInput("crocodile")
        hideKeyboard()
        tap(crocodileResult)
        compose.waitUntilAtLeastOneExists(hasTestTag("recording-$OTHER"), wait)
        val add = hasText("Add to My books") and hasAnyAncestor(hasTestTag("recording-$OTHER"))
        reveal(hasTestTag("recording-$OTHER"))
        if (compose.onAllNodes(add, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) tap(add, unmerged = true)
        waitUntilExists(hasText("On this phone", substring = true) and hasAnyAncestor(hasTestTag("recording-$OTHER")), unmerged = true)
        val bookReader = hasText(BOOK_READER) and hasAnyAncestor(hasTestTag("recording-$BOOK"))
        reveal(bookReader, up = true)
        waitUntilExists(hasText("On this phone", substring = true) and hasAnyAncestor(hasTestTag("recording-$BOOK")), unmerged = true)
        tap(bookReader, unmerged = true)

        reveal(hasTestTag("work-read"), up = true)
        tap(hasTestTag("work-read"))
        compose.waitUntilAtLeastOneExists(hasTestTag("reader-text"), wait)
        compose.onNode(hasTestTag("reader-text")).performScrollToNode(firstSentence)
        compose.waitUntilAtLeastOneExists(firstSentence, wait)
        // Wholly on the screen, so that the long-press lands on its first sentence (and not on the top bar).
        val sx = screen.widthPixels * 0.5f
        val sh = screen.heightPixels.toFloat()
        for (i in 0 until 5) {
            val top = node(firstSentence).positionOnScreen.y
            if (top >= sh * 0.15f && top <= sh * 0.7f) break
            if (top < sh * 0.15f) swipe(Offset(sx, sh * 0.40f), Offset(sx, sh * 0.60f)) else swipe(Offset(sx, sh * 0.60f), Offset(sx, sh * 0.40f))
        }
        Thread.sleep(800)
        val block = node(firstSentence)
        check(block.positionOnScreen.y > screen.heightPixels * 0.1f) { "the paragraph is not on the screen" }
        touch(block.positionOnScreen + Offset(60f, 30f), holdMs = 900)
        tap(hasText("Play from here"))
        waitUntil { container.player.state.value.isPlaying }
        Thread.sleep(300)
        container.player.pause()
        waitUntil { !container.player.state.value.isPlaying }
        // Search starts empty in the shot.
        backTo("search")
        compose.onNode(hasTestTag("search-field")).performTextClearance()
        hideKeyboard()
        backTo("home")
        // Home keeps its list where it was, so the Continue card, added above it meanwhile, is out of view: scroll to the top.
        val x = screen.widthPixels * 0.5f
        val h = screen.heightPixels.toFloat()
        swipe(Offset(x, h * 0.30f), Offset(x, h * 0.80f))
        swipe(Offset(x, h * 0.30f), Offset(x, h * 0.80f))
        Thread.sleep(1500)
    }

    /** Find a book in the catalog: Home, Search, the book page with its two recordings. */
    private fun find() {
        startShot("find")
        mark("home")
        screenshot("home")
        Thread.sleep(1500)
        tap(hasTestTag("nav-Search"))
        mark("search")
        Thread.sleep(700)
        tap(hasTestTag("search-field"))
        // Typed a few letters at a time: each input waits for the app to settle, so letter by letter is slow on the emulator.
        for (piece in "crocodile".chunked(3)) {
            compose.onNode(hasTestTag("search-field")).performTextInput(piece)
            Thread.sleep(60)
        }
        compose.waitUntilAtLeastOneExists(crocodileResult, wait)
        hideKeyboard()
        mark("results")
        Thread.sleep(1800)
        screenshot("search")
        tap(crocodileResult)
        compose.waitUntilAtLeastOneExists(hasTestTag("work-read"), wait)
        mark("book")
        Thread.sleep(1800)
        reveal(hasTestTag("recording-$OTHER"))
        mark("recordings")
        Thread.sleep(2200)
        screenshot("book")
        mark("recordings-end")
        stopShot()
    }

    /** Read along: the prepared book, its real text lit sentence by sentence as the voice reads it. */
    private fun read() {
        reveal(hasTestTag("work-read"), up = true)
        Thread.sleep(500)
        startShot("read")
        tap(hasTestTag("work-read"))
        compose.waitUntilAtLeastOneExists(hasTestTag("reader-text"), wait)
        mark("reader")
        Thread.sleep(1500)
        tap(hasContentDescription("Play") and hasAnyAncestor(hasTestTag("dock")))
        waitUntil { container.player.state.value.isPlaying }
        mark("playing")
        Thread.sleep(7000)
        screenshot("reader")
        Thread.sleep(6000)
        mark("read-end")
        // Paused, so that the place stays in the second paragraph of chapter I for the companion.
        tap(hasContentDescription("Pause") and hasAnyAncestor(hasTestTag("dock")))
        waitUntil { !container.player.state.value.isPlaying }
        stopShot()
    }

    /** Ask the companion in the reader; the answer is the stand-in gateway's example. */
    private fun ask() {
        startShot("ask")
        tap(hasTestTag("companion-spark"))
        compose.waitUntilAtLeastOneExists(hasText("Ask about the book"), wait)
        mark("sheet")
        Thread.sleep(2600)
        tap(hasText("Ask about the book"))
        compose.waitUntilAtLeastOneExists(hasTestTag("composer"), wait)
        mark("page")
        Thread.sleep(900)
        tap(hasTestTag("composer"))
        for (piece in QUESTION.chunked(4)) {
            compose.onNode(hasTestTag("composer")).performTextInput(piece)
            Thread.sleep(30)
        }
        hideKeyboard()
        mark("typed")
        Thread.sleep(600)
        tap(hasTestTag("send"))
        mark("sent")
        waitUntil { gateway.requests.isNotEmpty() }
        compose.waitUntilAtLeastOneExists(hasText(EXAMPLE_ANSWER.takeLast(30), substring = true), wait)
        mark("answered")
        Thread.sleep(3500)
        screenshot("companion")
        mark("ask-end")
        stopShot()

        // What the app sent: the book up to the place and the question, nothing past the place.
        val input = gateway.requests.last().input
        File(folder, "companion-request.txt").writeText(input)
        assertTrue("the request has the question", input.contains(QUESTION))
        assertTrue("the request has the book's text up to the place", input.contains("On the thirteenth of January") && input.contains(PLACE_PARAGRAPH))
        for (r in gateway.requests) assertFalse("a request went past the place:\n${r.input}", r.input.contains(PAST_THE_PLACE))
        marks.put("companion_requests", gateway.requests.size)
        marks.put("companion_request_ends", bookTextSent(input).split(Regex("\\s+")).takeLast(14).joinToString(" "))
        marks.put("companion_request_chars", input.length)
        backTo("work")
    }

    /** Make transcript for the other reader's recording, then its transcript following the voice. */
    private fun transcript() {
        val card = hasTestTag("recording-$OTHER")
        reveal(card)
        Thread.sleep(500)
        startShot("transcript")
        mark("card")
        Thread.sleep(1800)
        tap(hasTestTag("transcript-MAKE") and hasAnyAncestor(card), unmerged = true)
        compose.waitUntilAtLeastOneExists(hasTestTag("make-sheet"), wait)
        mark("sheet")
        Thread.sleep(2800)
        screenshot("make-transcript")
        tap(hasTestTag("make-go"))
        waitUntilExists(hasText("Making the transcript", substring = true) and hasAnyAncestor(card), unmerged = true)
        mark("making")
        Thread.sleep(2200)
        tap(hasText(OTHER_READER) and hasAnyAncestor(card), unmerged = true)
        Thread.sleep(600)
        reveal(hasTestTag("work-primary"), up = true)
        tap(hasTestTag("work-primary"))
        // Another recording of the same work: the app asks where it should start (P31).
        waitUntil { listOf("player", "start-chooser").any { compose.onAllNodes(hasTestTag(it)).fetchSemanticsNodes().isNotEmpty() } }
        if (compose.onAllNodes(hasTestTag("start-chooser")).fetchSemanticsNodes().isNotEmpty()) {
            mark("chooser")
            Thread.sleep(1500)
            tap(hasText("From the beginning"))
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("player"), wait)
        mark("player")
        // The status, part by part: the part listened to can be read once its first words are made.
        waitUntilExists(hasText("can be read now", substring = true), ms = 120_000)
        waitUntilExists(hasTestTag("player-transcript"), ms = 120_000)
        mark("player-transcript")
        Thread.sleep(2400)
        screenshot("player")
        // Contents: the parts, each with its transcript's state.
        tap(hasTestTag("player-contents"))
        compose.waitUntilAtLeastOneExists(hasTestTag("parts-sheet"), wait)
        mark("parts")
        Thread.sleep(2800)
        screenshot("parts")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(wait) { compose.onAllNodes(hasTestTag("parts-sheet")).fetchSemanticsNodes().isEmpty() }
        Thread.sleep(500)
        mark("parts-closed")
        tap(hasTestTag("player-transcript"))
        compose.waitUntilAtLeastOneExists(hasTestTag("transcript-text"), wait)
        mark("page")
        // The reading starts with LibriVox's notice; the story begins about 20 seconds in.
        waitUntil(90_000) { container.player.state.value.let { it.isPlaying && it.positionMs >= 19_000 } }
        mark("story")
        Thread.sleep(5000)
        screenshot("transcript")
        Thread.sleep(4000)
        mark("transcript-end")
        stopShot()
    }

    /** The book's text in a request: the block whose heading says it runs up to the reader's place (as [FakeGateway.standInAnswer] finds it). */
    private fun bookTextSent(input: String): String {
        val blocks = Regex("(?m)^== (.*) ==\\n").findAll(input).toList()
        val i = blocks.indexOfLast { "up to the reader's place" in it.groupValues[1] }
        if (i < 0) return input.trim()
        val end = if (i + 1 < blocks.size) blocks[i + 1].range.first else input.length
        return input.substring(blocks[i].range.last + 1, end).trim()
    }

    // --- Recording ---

    private var recording: ParcelFileDescriptor? = null
    private var shotStart = 0L
    private var shot = ""

    private fun startShot(name: String) {
        shot = name
        marks.put(name, JSONObject())
        recording = ui.executeShellCommand("screenrecord --size 720x1600 --bit-rate 6000000 --time-limit 170 $RAW/$name.mp4")
        shotStart = SystemClock.elapsedRealtime()
        Thread.sleep(1500)
        mark("start")
    }

    private fun mark(name: String) {
        marks.getJSONObject(shot).put(name, (SystemClock.elapsedRealtime() - shotStart) / 1000.0)
    }

    private fun stopShot() {
        Thread.sleep(600)
        mark("stop")
        for (pid in shell("pidof screenrecord").split(Regex("\\s+")).filter { it.isNotEmpty() && it.all(Char::isDigit) }) shell("kill -INT $pid")
        recording?.let { ParcelFileDescriptor.AutoCloseInputStream(it).use { s -> s.readBytes() } }
        recording = null
        Thread.sleep(500)
    }

    private fun screenshot(name: String) {
        shell("screencap -p $RAW/$name.png")
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    // --- Touches: real ones, through Android's input, as a finger gives them ---

    private fun node(matcher: SemanticsMatcher, unmerged: Boolean = false): SemanticsNode =
        compose.onAllNodes(matcher, useUnmergedTree = unmerged).fetchSemanticsNodes().first()

    private fun tap(matcher: SemanticsMatcher, unmerged: Boolean = false) {
        waitUntilExists(matcher, unmerged)
        compose.waitForIdle()
        val n = node(matcher, unmerged)
        touch(n.positionOnScreen + Offset(n.size.width / 2f, n.size.height / 2f))
    }

    private fun touch(p: Offset, holdMs: Long = 90) {
        val down = SystemClock.uptimeMillis()
        inject(down, down, MotionEvent.ACTION_DOWN, p)
        Thread.sleep(holdMs)
        inject(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, p)
        compose.waitForIdle()
    }

    private fun swipe(from: Offset, to: Offset, ms: Long = 500) {
        val down = SystemClock.uptimeMillis()
        inject(down, down, MotionEvent.ACTION_DOWN, from)
        val steps = (ms / 16).toInt()
        for (i in 1..steps) {
            Thread.sleep(16)
            val f = i / steps.toFloat()
            inject(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, from + (to - from) * f)
        }
        Thread.sleep(80)
        inject(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, to)
        compose.waitForIdle()
        Thread.sleep(400)
    }

    private fun inject(down: Long, at: Long, action: Int, p: Offset) {
        val e = MotionEvent.obtain(down, at, action, p.x, p.y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        ui.injectInputEvent(e, true)
        e.recycle()
    }

    private val screen get() = instrumentation.targetContext.resources.displayMetrics

    /** Swipes the page (up, or with [up] down towards its top) until [matcher] is wholly on the screen, above the gesture bar. */
    private fun reveal(matcher: SemanticsMatcher, up: Boolean = false) {
        val h = screen.heightPixels.toFloat()
        val x = screen.widthPixels * 0.5f
        repeat(12) {
            val n = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            if (n != null) {
                val top = n.positionOnScreen.y
                val bottom = top + n.size.height
                if (top >= h * 0.12f && bottom <= h * 0.93f) return
            }
            // Short strokes, so that a stroke does not carry the item past the screen's top.
            val bottom = n?.let { it.positionOnScreen.y + it.size.height }
            val tooHigh = n != null && n.positionOnScreen.y < h * 0.12f
            when {
                up || tooHigh -> swipe(Offset(x, h * 0.40f), Offset(x, h * 0.65f), ms = 450)
                bottom != null && bottom - h * 0.90f < h * 0.25f -> swipe(Offset(x, h * 0.70f), Offset(x, h * 0.70f - (bottom - h * 0.90f) - 60f), ms = 450)
                else -> swipe(Offset(x, h * 0.70f), Offset(x, h * 0.45f), ms = 450)
            }
        }
    }

    /** Closes the soft keyboard, if it is shown, with Back (which then only closes the keyboard). */
    private fun hideKeyboard() {
        compose.waitForIdle()
        Thread.sleep(300)
        if (shell("dumpsys input_method").contains("mInputShown=true")) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
            Thread.sleep(500)
        }
    }

    private fun backTo(tag: String) {
        repeat(6) {
            if (compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()) return
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
            Thread.sleep(600)
        }
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), wait)
    }

    private fun waitUntilExists(matcher: SemanticsMatcher, unmerged: Boolean = false, ms: Long = wait) =
        compose.waitUntil(ms) { compose.onAllNodes(matcher, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty() }

    private fun waitUntil(ms: Long = wait, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + ms
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < until) { "timed out" }
            Thread.sleep(100)
        }
    }

    private val crocodileResult = hasText("The Crocodile") and hasAnyAncestor(hasTestTag("search"))
    private val firstSentence = hasText(PLACE_PARAGRAPH, substring = true) and hasAnyAncestor(hasTestTag("reader-text"))

    companion object {
        /** Where the recordings and screenshots go (written by the shell). */
        const val RAW = "/sdcard/Download/libretto-tour"

        /** The build's prepared recording (Tony Addison) and the other reader's (Phillip Cryan). */
        const val BOOK = "11117"
        const val BOOK_READER = "Tony Addison"
        const val OTHER = "16158"
        const val OTHER_READER = "Phillip Cryan"

        const val QUESTION = "Who is Ivan Matveitch?"

        /** Where the place is set before the shots: the second paragraph of chapter I, short sentences of dialogue. */
        const val PLACE_PARAGRAPH = "capital idea!"

        /**
         * The supplied example answer, written for the tour from the first two paragraphs of
         * chapter I (the place is in the second). It is not an answer from ChatGPT.
         */
        const val EXAMPLE_ANSWER = "Ivan Matveitch is the narrator’s cultured friend: a colleague in the same department, " +
            "and a distant relation. He is about to travel abroad, so he is free this morning, and he is as eager as his wife, " +
            "Elena Ivanovna, to see the crocodile on show in the Arcade. Up to your place, that is all the book has said about him."

        /** From the third paragraph of chapter I, past the place: the request must not contain it. */
        const val PAST_THE_PLACE = "I have never seen Ivan Matveitch"
    }
}
