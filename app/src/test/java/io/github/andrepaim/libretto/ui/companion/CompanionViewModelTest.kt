package io.github.andrepaim.libretto.ui.companion

import io.github.andrepaim.libretto.companion.AccountState
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.AnswerRef
import io.github.andrepaim.libretto.companion.Exchange
import io.github.andrepaim.libretto.companion.Feature
import io.github.andrepaim.libretto.companion.ReadingCompanion
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.companion.ReportReason
import io.github.andrepaim.libretto.companion.SignInProblem
import io.github.andrepaim.libretto.fake.FakeCompanion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The companion's screens as their view model sees them, fed by the fake. */
@OptIn(ExperimentalCoroutinesApi::class)
class CompanionViewModelTest {
    private val place = Limit.TextPlace(sentence = 40, chapter = "Chapter II", opening = "Curiouser and curiouser!")

    private class Rig(scope: CoroutineScope, limit: Limit?, signedIn: Boolean, languages: List<String>) {
        val limits = MutableStateFlow(limit)
        val fake = FakeCompanion(scope, limits, noPlace = NoPlace.NOT_STARTED, signedIn = signedIn, bookTitle = "Alice’s Adventures in Wonderland")
        var made = 0
        val vm = CompanionViewModel({ made++; fake }, languages = { languages })
        val ui get() = vm.state.value
    }

    private fun TestScope.rig(limit: Limit? = place, signedIn: Boolean = true, languages: List<String> = listOf("en")): Rig {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return Rig(backgroundScope, limit, signedIn, languages)
    }

    /** Runs what is due, and [ms] of answers arriving. */
    private fun TestScope.settle(ms: Long = 60_000) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private val browser: (String) -> Unit = {}

    private val Rig.menu get() = (ui.sheet as CompanionSheet.Menu).content

    @Test fun bookmarkOpensAnEditableQuestionAfterConsentAndOnlySendsOnRequest() = runTest {
        val r = rig(signedIn = false)
        r.vm.askBookmark(39, "The rabbit looked at its watch.")
        settle()
        assertEquals(MenuContent.Consent(), r.menu)
        r.vm.continueWithChatGpt(browser)
        settle()
        val draft = r.ui.page as CompanionPage.Ask
        assertEquals("The rabbit looked at its watch.", draft.bookmark?.text)
        assertTrue(draft.draft.isNotBlank())
        assertTrue(r.fake.requests.isEmpty())
        r.vm.setDraft("Why the watch?")
        r.vm.send()
        settle()
        assertEquals(listOf("ask Why the watch?\n\n“The rabbit looked at its watch.”"), r.fake.requests)
        assertNull((r.ui.page as CompanionPage.Ask).bookmark)
        assertEquals(place, r.limits.value)
    }

    @Test fun rewindingBeforeABookmarkBlocksSendingAndClosingClearsItsPassage() = runTest {
        val r = rig()
        r.vm.askBookmark(40, "The rabbit vanished.")
        settle()
        r.limits.value = place.copy(sentence = 39)
        settle()
        assertTrue((r.ui.page as CompanionPage.Ask).bookmarkBlocked)
        r.vm.send()
        settle()
        assertTrue(r.fake.requests.isEmpty())
        r.vm.closePage()
        r.vm.openAsk()
        assertNull((r.ui.page as CompanionPage.Ask).bookmark)
    }

    @Test fun decliningConsentForABookmarkForgetsTheDraft() = runTest {
        val r = rig(signedIn = false)
        r.vm.askBookmark(39, "A watch.")
        r.vm.notNow()
        r.vm.signInAgain()
        r.vm.continueWithChatGpt(browser)
        settle()
        assertNull(r.ui.page)
        assertTrue(r.fake.requests.isEmpty())
    }

    @Test fun nothingOfTheCompanionIsMadeBeforeItIsOpened() = runTest {
        val r = rig()
        settle()
        assertEquals(0, r.made)
        assertNull(r.ui.sheet)
        r.vm.open(Origin.READER)
        settle()
        assertEquals(1, r.made)
        assertEquals(MenuContent.Features(place, AccountState.SignedIn(usingPlan = true)), r.menu)
        assertTrue(r.fake.requests.isEmpty())
    }

    @Test fun theSheetSaysWhatTheCompanionCanDoNow() = runTest {
        val r = rig(limit = null, signedIn = false)
        r.vm.open(Origin.PLAYER)
        settle()
        assertEquals(MenuContent.NoPlace(NoPlace.NOT_STARTED), r.menu)

        r.limits.value = place
        settle()
        assertEquals(MenuContent.Consent(), r.menu) // the first time: Libretto's own consent
        r.vm.notNow()
        settle()
        assertEquals(MenuContent.Off(OffWhy.NOT_NOW), r.menu)
        r.vm.closeSheet()
        r.vm.open(Origin.READER)
        settle()
        assertEquals(MenuContent.Off(OffWhy.NOT_NOW), r.menu) // remembered
        r.vm.signInAgain()
        assertEquals(MenuContent.Consent(), r.menu)

        r.fake.script.signIn = SignInProblem.DECLINED
        r.vm.continueWithChatGpt(browser)
        runCurrent()
        assertEquals(MenuContent.SigningIn, r.menu)
        settle()
        assertEquals(MenuContent.Off(OffWhy.DECLINED), r.menu)

        r.fake.script.signIn = SignInProblem.NO_NETWORK
        r.vm.signInAgain()
        r.vm.continueWithChatGpt(browser)
        settle()
        assertEquals(MenuContent.Off(OffWhy.NO_NETWORK), r.menu)

        r.fake.script.signIn = SignInProblem.FAILED
        r.vm.signInAgain()
        r.vm.continueWithChatGpt(browser)
        settle()
        assertEquals(MenuContent.Off(OffWhy.FAILED), r.menu)

        r.fake.script.signIn = null
        r.fake.script.usingPlan = false
        r.vm.signInAgain()
        r.vm.continueWithChatGpt(browser)
        settle()
        assertEquals(MenuContent.Features(place, AccountState.SignedIn(usingPlan = false)), r.menu)

        r.vm.signOut()
        settle()
        assertEquals(MenuContent.Consent(), r.menu)
    }

    @Test fun theStorySoFarShowsThePartialAnswerAsItArrives() = runTest {
        val r = rig()
        r.fake.script.storySoFar = "Alice, bored on a riverbank, sees a White Rabbit with a waistcoat and a watch."
        r.vm.open(Origin.READER)
        settle()
        r.vm.openStorySoFar()
        runCurrent()
        assertNull("the sheet gives way to the page", r.ui.sheet)
        val page = { r.ui.page as CompanionPage.StorySoFar }
        assertEquals(Answer.Waiting, page().answer)
        assertEquals(place, page().limit)
        settle(250)
        val partial = page().answer as Answer.Arriving
        assertTrue(partial.text, partial.text.isNotEmpty() && partial.text.length < 70)
        settle()
        assertEquals("Alice, bored on a riverbank, sees a White Rabbit with a waistcoat and a watch.", (page().answer as Answer.Done).text)
        r.vm.closePage()
        assertNull(r.ui.page)
    }

    @Test fun aProblemIsNamedAndTryAgainAsksAgain() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        settle()
        r.fake.script.problem = Problem.AllowanceUsedUp(null)
        r.vm.openStorySoFar()
        settle()
        assertEquals(Answer.Failed(Problem.AllowanceUsedUp(null)), (r.ui.page as CompanionPage.StorySoFar).answer)
        r.fake.script.problem = null
        r.vm.tryAgain()
        settle()
        assertTrue((r.ui.page as CompanionPage.StorySoFar).answer is Answer.Done)
        assertEquals(listOf("storySoFar", "storySoFar"), r.fake.requests)
    }

    @Test fun leavingAPageStopsItsRequest() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        r.vm.setDraft("Why does Alice keep changing size?")
        r.vm.send()
        settle(250)
        r.vm.closePage()
        settle()
        assertTrue("an answer left part-way is not kept", r.fake.conversation.value.isEmpty())
    }

    @Test fun askKeepsTheConversation() = runTest {
        val r = rig()
        r.fake.script.ask = { q -> "So far, because of what she drinks and eats. ($q)" }
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        val page = { r.ui.page as CompanionPage.Ask }
        assertTrue(page().turns.isEmpty())
        r.vm.setDraft("  ")
        r.vm.send()
        assertTrue("nothing to send", r.fake.requests.isEmpty())
        r.vm.setDraft("Why does Alice keep changing size?")
        r.vm.send()
        runCurrent()
        assertEquals("", page().draft)
        assertEquals("Why does Alice keep changing size?", page().turns.single().question)
        settle()
        assertTrue(page().turns.single().answer is Answer.Done)
        r.vm.setDraft("And the key?")
        r.vm.send()
        settle()
        assertEquals(listOf("Why does Alice keep changing size?", "And the key?"), page().turns.map { it.question })
        // Opened again: the kept exchanges are shown once.
        r.vm.closePage()
        r.vm.openAsk()
        assertEquals(listOf("Why does Alice keep changing size?", "And the key?"), page().turns.map { it.question })
        assertTrue(page().turns.all { it.answer is Answer.Done })
    }

    /**
     * A companion whose kept conversation is read [loaded] late, as the app's is read from its file a
     * moment after the companion is made: the conversation is what was read, then the fake's new
     * exchanges, less those in [hidden] (gone past the limit when the place moves back).
     */
    private class LateRig(scope: CoroutineScope) {
        val limits = MutableStateFlow<Limit?>(Limit.TextPlace(40, "Chapter II", "Curiouser and curiouser!"))
        val fake = FakeCompanion(scope, limits, bookTitle = "Alice’s Adventures in Wonderland")
        val loaded = MutableStateFlow<List<Exchange>>(emptyList())
        val hidden = MutableStateFlow<Set<AnswerRef>>(emptySet())
        val companion = object : ReadingCompanion by fake {
            override val conversation: StateFlow<List<Exchange>> =
                combine(loaded, fake.conversation, hidden) { l, f, h -> (l + f).filter { it.ref !in h } }
                    .stateIn(scope, SharingStarted.Eagerly, emptyList())
        }
        val vm = CompanionViewModel({ companion }, languages = { listOf("en") })
        val pages = mutableListOf<CompanionPage.Ask>()
        val page get() = vm.state.value.page as CompanionPage.Ask
    }

    private fun TestScope.lateRig(): LateRig {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val r = LateRig(backgroundScope)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            r.vm.state.collect { u -> (u.page as? CompanionPage.Ask)?.let { r.pages += it } }
        }
        return r
    }

    private val earlier = listOf(
        Exchange("Who is the White Rabbit?", "A rabbit in a waistcoat, always late.", AnswerRef("turn-1-10")),
        Exchange("Why is Alice crying?", "She is too big to go through the little door.", AnswerRef("turn-2-30")),
    )

    @Test fun keptExchangesReadAfterThePageOpenedAreShown() = runTest {
        val r = lateRig()
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        runCurrent()
        assertTrue(r.page.turns.isEmpty())
        r.loaded.value = earlier
        runCurrent()
        assertEquals(earlier.map { it.question }, r.page.turns.map { it.question })
        assertEquals(earlier.map { Answer.Done(it.answer, it.ref) }, r.page.turns.map { it.answer })
    }

    @Test fun aQuestionAskedBeforeTheKeptOnesAreReadStaysLastAndOnce() = runTest {
        val r = lateRig()
        r.fake.script.ask = { "Because of what she drinks and eats." }
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        r.vm.setDraft("Why does Alice keep changing size?")
        r.vm.send()
        settle(250)
        assertTrue(r.page.turns.single().answer is Answer.Arriving)
        r.loaded.value = earlier
        runCurrent()
        assertEquals(earlier.map { it.question } + "Why does Alice keep changing size?", r.page.turns.map { it.question })
        assertTrue("still being written", r.page.turns.last().answer is Answer.Arriving)
        settle()
        assertEquals(earlier.map { it.question } + "Why does Alice keep changing size?", r.page.turns.map { it.question })
        assertEquals(Answer.Done("Because of what she drinks and eats.", r.fake.conversation.value.single().ref), r.page.turns.last().answer)

        // At no moment was an exchange shown twice, or the answer being written anywhere but last, or shorter than before.
        var written = 0
        for (p in r.pages) {
            assertEquals(p.turns.toString(), p.turns.map { it.question }.distinct().size, p.turns.size)
            val mine = p.turns.indexOfFirst { it.question == "Why does Alice keep changing size?" }
            if (mine >= 0) {
                assertEquals(p.turns.toString(), p.turns.size - 1, mine)
                val text = when (val a = p.turns[mine].answer) {
                    is Answer.Arriving -> a.text
                    is Answer.Done -> a.text
                    else -> ""
                }
                assertTrue(p.turns.toString(), text.length >= written)
                written = text.length
            }
        }

        // Opened again: the same exchanges, in the same order, once.
        r.vm.closePage()
        r.vm.openAsk()
        runCurrent()
        assertEquals(earlier.map { it.question } + "Why does Alice keep changing size?", r.page.turns.map { it.question })
    }

    @Test fun exchangesPastThePlaceLeaveTheOpenPageWhenThePlaceMovesBack() = runTest {
        val r = lateRig()
        r.loaded.value = earlier
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        r.vm.setDraft("And the key?")
        r.vm.send()
        settle()
        assertEquals(earlier.map { it.question } + "And the key?", r.page.turns.map { it.question })
        val mine = r.fake.conversation.value.single().ref
        // The place moves back before both the second kept exchange and the one just made.
        val back = Limit.TextPlace(20, "Chapter I", "Down the Rabbit-Hole")
        r.limits.value = back
        r.hidden.value = setOf(earlier[1].ref, mine)
        runCurrent()
        assertEquals(listOf(earlier[0].question), r.page.turns.map { it.question })
        assertEquals(back, r.page.limit)
    }

    @Test fun whoIsThisAnswersInASheetAndAskMoreOpensTheConversation() = runTest {
        val r = rig()
        r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        settle()
        val sheet = r.ui.sheet as CompanionSheet.WhoIs
        assertEquals("White Rabbit", sheet.name)
        assertEquals(place, sheet.limit)
        assertTrue(sheet.answer is Answer.Done)
        r.vm.askMore()
        assertNull(r.ui.sheet)
        assertTrue((r.ui.page as CompanionPage.Ask).draft.contains("White Rabbit"))
    }

    @Test fun aPassagePastThePlaceOffersToMoveThePlaceThere() = runTest {
        val r = rig()
        var moved = 0
        r.vm.explain(sentence = 52, passage = "And she went on planning to herself how she would manage it.", move = {
            moved++
            r.limits.value = Limit.TextPlace(52, "Chapter II", "And she went on planning")
        })
        settle()
        assertEquals(Answer.PastYourPlace, (r.ui.sheet as CompanionSheet.Explain).answer)
        assertTrue("nothing was sent", r.fake.requests.isEmpty())
        r.vm.movePlaceHere()
        settle()
        assertEquals(1, moved)
        val sheet = r.ui.sheet as CompanionSheet.Explain
        assertTrue(sheet.answer is Answer.Done)
        assertEquals(Limit.TextPlace(52, "Chapter II", "And she went on planning"), sheet.limit)
        assertEquals(listOf("explain 52 en"), r.fake.requests)
    }

    @Test fun explainIsInEnglishOrThePhonesLanguage() = runTest {
        val r = rig(languages = listOf("en", "pt-BR"))
        r.vm.explain(sentence = 40, passage = "“Curiouser and curiouser!” cried Alice", move = {})
        settle()
        val sheet = { r.ui.sheet as CompanionSheet.Explain }
        assertEquals(listOf("en", "pt-BR"), sheet().languages)
        assertEquals("en", sheet().language)
        r.vm.chooseLanguage("pt-BR")
        settle()
        assertEquals("pt-BR", sheet().language)
        assertTrue((sheet().answer as Answer.Done).text.startsWith("Esta"))
        assertEquals(listOf("explain 40 en", "explain 40 pt-BR"), r.fake.requests)
    }

    /** #34: the consent names what is sent: the book's text, or for a recording followed from its transcript, that transcript. */
    @Test fun theConsentNamesWhatIsSent() = runTest {
        val r = rig(signedIn = false)
        r.vm.open(Origin.READER)
        settle()
        assertEquals(MenuContent.Consent(Sent.BOOK_TEXT), r.menu)
        r.limits.value = Limit.Heard(part = 2, ms = 250_000, title = "Chapter 2", opening = "The ferry left")
        settle()
        assertEquals(MenuContent.Consent(Sent.TRANSCRIPT), r.menu)
    }

    @Test fun fromATranscriptThePhraseFeaturesAreAskedForWithThePhrase() = runTest {
        val heard = Limit.Heard(part = 2, ms = 250_000, title = "Chapter 2", opening = "The ferry left")
        val r = rig(limit = heard, languages = listOf("en", "pt-BR"))
        val phrase = libretto.core.transcript.PhraseRef(1, 7)
        r.vm.whoIsInPhrase(phrase, "Ivan Matveitch", move = {})
        settle()
        val who = r.ui.sheet as CompanionSheet.WhoIs
        assertEquals(phrase, who.phrase)
        assertTrue(who.answer is Answer.Done)
        r.vm.explainPhrase(phrase, "The ferry left at dawn.", move = {})
        settle()
        r.vm.chooseLanguage("pt-BR")
        settle()
        assertEquals(phrase, (r.ui.sheet as CompanionSheet.Explain).phrase)
        assertEquals(listOf("whoIsInPhrase Ivan Matveitch 1 7", "explainPhrase 1 7 en", "explainPhrase 1 7 pt-BR"), r.fake.requests)
        // A phrase not heard yet: nothing is sent, and the audio can be moved there.
        var moved = 0
        r.vm.explainPhrase(libretto.core.transcript.PhraseRef(3, 0), "Later.", move = { moved++ })
        settle()
        assertEquals(Answer.PastYourPlace, (r.ui.sheet as CompanionSheet.Explain).answer)
        assertEquals(3, r.fake.requests.size)
        r.vm.movePlaceHere()
        settle()
        assertEquals(1, moved)
    }

    @Test fun aPassageAskedBeforeSignInIsAnsweredOnceSignedIn() = runTest {
        val r = rig(signedIn = false)
        r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        settle()
        assertEquals(MenuContent.Consent(), r.menu)
        r.vm.continueWithChatGpt(browser)
        settle()
        assertTrue((r.ui.sheet as CompanionSheet.WhoIs).answer is Answer.Done)
    }

    @Test fun aReportIsKeptOnThePhone() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        settle()
        r.vm.openStorySoFar()
        settle()
        val done = (r.ui.page as CompanionPage.StorySoFar).answer as Answer.Done
        r.vm.report(done.ref, Feature.STORY_SO_FAR)
        assertEquals(ReportSheet(done.ref, Feature.STORY_SO_FAR), r.ui.report)
        r.vm.saveReport()
        settle()
        assertTrue("a reason is needed first", r.fake.reports.isEmpty())
        r.vm.chooseReason(ReportReason.GIVES_AWAY_LATER)
        r.vm.setNote("It says who wins.")
        r.vm.saveReport()
        settle()
        assertEquals(ReportSaved.KEPT, r.ui.report?.saved)
        assertEquals(ReportReason.GIVES_AWAY_LATER, r.fake.reports.single().reason)
        assertEquals("It says who wins.", r.fake.reports.single().note)
        r.vm.closeReport()
        assertNull(r.ui.report)
        assertTrue("the page stays", r.ui.page is CompanionPage.StorySoFar)
    }

    @Test fun dismissingAReportOverAPageLeavesThePageWorking() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        settle()
        r.vm.openStorySoFar()
        settle()
        val done = (r.ui.page as CompanionPage.StorySoFar).answer as Answer.Done
        r.vm.report(done.ref, Feature.STORY_SO_FAR)
        // The sheet is swiped away: the screen closes the report and any sheet.
        r.vm.closeReport()
        r.vm.closeSheet()
        r.vm.tryAgain()
        settle()
        assertEquals("Try again still asks", listOf("storySoFar", "storySoFar"), r.fake.requests)
    }

    @Test fun aReportThatCannotBeKeptSaysSo() = runTest {
        val r = rig()
        r.fake.script.keepsReports = false
        r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        settle()
        val done = (r.ui.sheet as CompanionSheet.WhoIs).answer as Answer.Done
        r.vm.report(done.ref, Feature.WHO_IS)
        r.vm.chooseReason(ReportReason.WRONG)
        r.vm.saveReport()
        settle()
        assertEquals(ReportSaved.NOT_KEPT, r.ui.report?.saved)
    }

    @Test fun reconnectingIsOfferedWhenTheSignInHasToBeRenewed() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        settle()
        r.fake.script.problem = Problem.NeedsReconnecting
        r.vm.openStorySoFar()
        settle()
        assertEquals(Answer.Failed(Problem.NeedsReconnecting), (r.ui.page as CompanionPage.StorySoFar).answer)
        r.fake.script.problem = null
        r.vm.reconnect(browser)
        settle()
        assertTrue("asked again once signed in", (r.ui.page as CompanionPage.StorySoFar).answer is Answer.Done)
        r.fake.script.problem = Problem.NeedsReconnecting
        r.vm.tryAgain()
        settle()
        r.vm.closePage()
        r.vm.open(Origin.READER)
        settle()
        assertEquals(MenuContent.Reconnect, r.menu)
    }

    /**
     * Each question's "Try again" asks that question again ([CompanionViewModel.retry]), not the one
     * sent last, and the page keeps every exchange once, where it was asked (issue #29: one shared
     * Try again asked the later, kept, question again, and showing it crashed).
     */
    @Test fun tryAgainUnderAnEarlierFailedQuestionAsksThatQuestion() = runTest {
        val r = rig()
        r.fake.script.ask = { q -> "An answer to $q" }
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        val page = { r.ui.page as CompanionPage.Ask }
        r.fake.script.problem = Problem.NoNetwork
        r.vm.setDraft("Who is the Hatter?")
        r.vm.send()
        settle()
        assertEquals(Answer.Failed(Problem.NoNetwork), page().turns.single().answer)
        r.fake.script.problem = null
        r.vm.setDraft("Why is the Queen angry?")
        r.vm.send()
        settle()
        assertTrue(page().turns.last().answer is Answer.Done)
        // "Try again" under the first, failed, question.
        val failed = page().turns.first()
        assertEquals("Who is the Hatter?", failed.question)
        r.vm.retry(failed)
        settle()
        assertEquals(listOf("ask Who is the Hatter?", "ask Why is the Queen angry?", "ask Who is the Hatter?"), r.fake.requests)
        assertEquals(listOf("Who is the Hatter?", "Why is the Queen angry?"), page().turns.map { it.question })
        assertTrue(page().turns.all { it.answer is Answer.Done })
    }

    /** While one answer is still being made, another question's Try again waits: the answer under way is not cut off. */
    /**
     * #70: a question ChatGPT declined comes back to the field, to be asked another way; one being
     * written there already is left alone. Try again under it is offered too, as for a failed answer.
     */
    @Test fun aDeclinedQuestionComesBackToTheFieldToBeAskedAnotherWay() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        val page = { r.ui.page as CompanionPage.Ask }
        r.fake.script.problem = Problem.Declined
        r.vm.setDraft("Who wins in the end?")
        r.vm.send()
        settle()
        assertEquals(Answer.Failed(Problem.Declined), page().turns.single().answer)
        assertEquals("Who wins in the end?", page().draft)
        // Asked again as it was, it is declined again: what the person has started writing stays.
        r.vm.setDraft("What happens in chapter one?")
        r.vm.retry(page().turns.single())
        settle()
        assertEquals("What happens in chapter one?", page().draft)
        assertEquals(listOf("ask Who wins in the end?", "ask Who wins in the end?"), r.fake.requests)
    }

    @Test fun tryAgainWaitsForTheAnswerBeingMade() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        settle()
        r.vm.openAsk()
        val page = { r.ui.page as CompanionPage.Ask }
        r.fake.script.problem = Problem.NoNetwork
        r.vm.setDraft("Who is the Hatter?")
        r.vm.send()
        settle()
        r.fake.script.problem = null
        r.vm.setDraft("Why is the Queen angry?")
        r.vm.send()
        settle(250)
        assertTrue(page().turns.last().answer is Answer.Arriving)
        r.vm.retry(page().turns.first())
        settle()
        assertEquals(listOf("ask Who is the Hatter?", "ask Why is the Queen angry?"), r.fake.requests)
        assertTrue(page().turns.last().answer is Answer.Done)
    }

    /**
     * #158: the place moves back before the question's place while its answer is still being
     * written. The kept exchange is past the new place, so the conversation never has it; the
     * page hides it all the same, partial or done, by the limit it was asked at, and shows it
     * again when the place is back there.
     */
    @Test fun anAnswerFinishedAfterThePlaceMovedBackBeforeItLeavesThePage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val limits = MutableStateFlow<Limit?>(place)
        val fake = FakeCompanion(backgroundScope, limits, bookTitle = "Alice’s Adventures in Wonderland")
        // As the app's conversation: the kept exchanges the place now may use (here: whose question is not past it).
        val past = MutableStateFlow<Set<String>>(emptySet())
        val companion = object : ReadingCompanion by fake {
            override val conversation: StateFlow<List<Exchange>> =
                combine(fake.conversation, past) { f, p -> f.filter { it.question !in p } }.stateIn(backgroundScope, SharingStarted.Eagerly, emptyList())
        }
        fake.script.ask = { "Because of what she drinks and eats." }
        val vm = CompanionViewModel({ companion }, languages = { listOf("en") })
        vm.open(Origin.READER)
        settle()
        vm.openAsk()
        vm.setDraft("And the key?")
        vm.send()
        settle(250)
        assertTrue((vm.state.value.page as CompanionPage.Ask).turns.single().answer is Answer.Arriving)
        // The lock screen's back 15 s, again and again: the place is now before the question's.
        limits.value = Limit.TextPlace(20, "Chapter I", "Down the Rabbit-Hole")
        past.value = setOf("And the key?")
        runCurrent()
        assertEquals("the partial answer leaves at once", emptyList<String>(), (vm.state.value.page as CompanionPage.Ask).turns.map { it.question })
        settle()
        val page = vm.state.value.page as CompanionPage.Ask
        assertEquals(Limit.TextPlace(20, "Chapter I", "Down the Rabbit-Hole"), page.limit)
        assertEquals("nothing past the place is on the page", emptyList<String>(), page.turns.map { it.question })
        // Back at the place it was asked at: there again, done.
        limits.value = place
        past.value = emptySet()
        settle()
        val again = (vm.state.value.page as CompanionPage.Ask).turns
        assertEquals(listOf("And the key?"), again.map { it.question })
        assertTrue(again.single().answer is Answer.Done)
    }

    /** #158: the order of limits, for the page: the text's by sentence, a transcript's by part and time. */
    @Test fun limitsAreOrderedAlongTheBook() {
        assertTrue(Limit.TextPlace(20, null, "").isBefore(Limit.TextPlace(40, null, "")))
        assertTrue(!Limit.TextPlace(40, null, "").isBefore(Limit.TextPlace(40, "x", "y")))
        assertTrue(Limit.Heard(1, 90_000).isBefore(Limit.Heard(2, 0)))
        assertTrue(Limit.Heard(2, 10_000).isBefore(Limit.Heard(2, 20_000)))
        assertTrue("different kinds: no order", !Limit.Heard(1, 0).isBefore(Limit.TextPlace(40, null, "")))
    }

    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    /**
     * #159, the same fault as #154: with the Ask page closed, the real companion does not sort the conversation again
     * when only the place moves (#71). Opened again after a move back, the page publishes the
     * conversation as last sorted, for the later place, before the sort for the new place is done.
     */
    @Test fun askOpenedAgainAfterThePlaceMovedBackShowsNothingPastIt() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        runTest(dispatcher) {
            val app = io.github.andrepaim.libretto.companion.SaltRoadRig(this, dispatcher, tmp.root).process()
            val c = app.companion
            val vm = CompanionViewModel({ c }, languages = { listOf("en") })
            fun lastOf(prefix: String) = io.github.andrepaim.libretto.companion.SaltRoadApp.let { it.chapter(it.firstWithTitle(prefix)).last() }
            app.markPlace(lastOf("CHAPTER I."))
            c.ask("Who rows the ferry?").collect {}
            app.markPlace(lastOf("CHAPTER III."))
            c.ask("What is on the bridge?").collect {}
            vm.openAsk()
            advanceUntilIdle()
            val page = { vm.state.value.page as CompanionPage.Ask }
            assertEquals(listOf("Who rows the ferry?", "What is on the bridge?"), page().turns.map { it.question })
            vm.closePage()
            advanceUntilIdle()
            // Back to chapter I with the page closed, then the page opened again.
            app.markPlace(lastOf("CHAPTER I."))
            vm.openAsk()
            assertEquals("the first page shown has nothing past the place", listOf("Who rows the ferry?"), page().turns.map { it.question })
            advanceUntilIdle()
            assertEquals(listOf("Who rows the ferry?"), page().turns.map { it.question })
            vm.closePage()
            app.kill()
        }
    }
}
