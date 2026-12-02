package io.github.andrepaim.libretto

import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeGateway
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** The container gives the screens the account and the gateway, made only when first asked for. */
class ContainerAiTest {
    private val dispatcher = StandardTestDispatcher()
    private val none = object : PackFiles {
        override fun list() = emptyList<String>()
        override fun read(name: String): String? = null
    }

    @Test fun `the account and the gateway are made on first use, once`() = runTest(dispatcher) {
        var made = 0
        val account = FakeAccount(AccountState.SignedIn())
        val gateway = FakeGateway()
        val container = DefaultAppContainer(BookSource.once(none, dispatcher), TestScope(dispatcher), io = dispatcher,
            account = { made++; account }, ai = { made++; gateway })
        advanceUntilIdle()
        assertEquals("nothing of the account is made at start", 0, made)
        assertSame(account, container.account)
        assertSame(gateway, container.ai)
        assertSame(account, container.account)
        assertEquals(2, made)
    }

    @Test fun `without real ones the container gives the fakes`() = runTest(dispatcher) {
        val container: AppContainer = DefaultAppContainer(BookSource.once(none, dispatcher), TestScope(dispatcher), io = dispatcher)
        assertTrue(container.account is FakeAccount)
        assertTrue(container.ai is FakeGateway)
    }
}
