package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.ui.companion.MenuContent
import io.github.andrepaim.libretto.ui.companion.menuContent
import libretto.core.companion.OffReason
import org.junit.Assert.assertEquals
import org.junit.Test
import io.github.andrepaim.libretto.ai.AccountState as Ai

/** How core's and ai/'s states reach the seam the screens read. */
class SeamMappingTest {
    @Test fun everyReasonCoreGivesForNoLimitHasAStateOnTheSeam() {
        assertEquals(NoPlace.NOT_STARTED, SeamMapping.noPlaceOf(OffReason.NO_PLACE, hasText = true))
        assertEquals(NoPlace.NO_TEXT, SeamMapping.noPlaceOf(OffReason.NO_PLACE, hasText = false))
        assertEquals(NoPlace.NO_TEXT, SeamMapping.noPlaceOf(OffReason.NO_TEXT, hasText = false))
        assertEquals(NoPlace.NOT_IN_THIS_TEXT, SeamMapping.noPlaceOf(OffReason.OTHER_EDITION, hasText = true))
        assertEquals(NoPlace.NOT_IN_THIS_TEXT, SeamMapping.noPlaceOf(OffReason.PLACE_NOT_IN_TEXT, hasText = true))
        assertEquals(NoPlace.TRANSCRIPT_NOT_SUPPORTED, SeamMapping.noPlaceOf(OffReason.TRANSCRIPT_NOT_SUPPORTED, hasText = true))
    }

    @Test fun theAccountsStatesReachTheSeam() {
        assertEquals(AccountState.Checking, SeamMapping.accountOf(Ai.Checking, cancelled = false))
        assertEquals(AccountState.SignedOut(), SeamMapping.accountOf(Ai.SignedOut(), cancelled = false))
        assertEquals(AccountState.SigningIn, SeamMapping.accountOf(Ai.SigningIn(Ai.SigningIn.Step.RETURN_TO_APP), cancelled = false))
        assertEquals(AccountState.SignedIn(usingPlan = true), SeamMapping.accountOf(Ai.SignedIn(listOf("m")), cancelled = false))
        assertEquals(AccountState.NeedsReconnecting, SeamMapping.accountOf(Ai.NeedsReconnecting(AiProblem.NoNetwork, canRetry = true), cancelled = false))
        // Declined on OpenAI's page: off, and why. Cancelled in the app: back to the consent, with no problem.
        assertEquals(AccountState.SignedOut(SignInProblem.DECLINED), SeamMapping.accountOf(Ai.SignedOut(AiProblem.SignInDeclined), cancelled = false))
        assertEquals(AccountState.SignedOut(), SeamMapping.accountOf(Ai.SignedOut(AiProblem.SignInDeclined), cancelled = true))
        assertEquals(AccountState.SignedOut(SignInProblem.NO_NETWORK), SeamMapping.accountOf(Ai.SignedOut(AiProblem.NoNetwork), cancelled = true))
        assertEquals(AccountState.SignedOut(SignInProblem.NO_ACCESS), SeamMapping.accountOf(Ai.SignedOut(AiProblem.NoAccess), cancelled = false))
        assertEquals(AccountState.SignedOut(SignInProblem.SERVICE_BUSY), SeamMapping.accountOf(Ai.SignedOut(AiProblem.ServiceUnavailable), cancelled = false))
        for (p in listOf(AiProblem.Failed, AiProblem.AllowanceUsedUp, AiProblem.NeedsReconnecting)) {
            assertEquals(AccountState.SignedOut(SignInProblem.FAILED), SeamMapping.accountOf(Ai.SignedOut(p), cancelled = false))
        }
    }

    @Test fun everyProblemOfARequestHasAProblemOnTheSeam() {
        assertEquals(Problem.AllowanceUsedUp(null), SeamMapping.problemOf(AiProblem.AllowanceUsedUp))
        assertEquals(Problem.NoNetwork, SeamMapping.problemOf(AiProblem.NoNetwork))
        assertEquals(Problem.ServiceBusy, SeamMapping.problemOf(AiProblem.ServiceUnavailable))
        assertEquals(Problem.NeedsReconnecting, SeamMapping.problemOf(AiProblem.NeedsReconnecting))
        assertEquals(Problem.NoAccess, SeamMapping.problemOf(AiProblem.NoAccess))
        assertEquals(Problem.Failed, SeamMapping.problemOf(AiProblem.Failed))
        assertEquals(Problem.Failed, SeamMapping.problemOf(AiProblem.SignInDeclined))
    }

    @Test fun explainsLanguageTagIsGivenToTheModelAsAName() {
        assertEquals("English", SeamMapping.languageName("en"))
        assertEquals("Portuguese (Brazil)", SeamMapping.languageName("pt-BR"))
        assertEquals("English", SeamMapping.languageName(""))
        assertEquals("English", SeamMapping.languageName("und"))
    }

    @Test fun whileTheStoredConnectionIsReadTheSheetSaysSoAndOffersNothingYet() {
        val state = CompanionState(Limit.TextPlace(3, "I", "It began"), account = AccountState.Checking)
        assertEquals(MenuContent.Checking, menuContent(state))
        assertEquals(Availability.NOT_SIGNED_IN, state.availability)
    }
}
