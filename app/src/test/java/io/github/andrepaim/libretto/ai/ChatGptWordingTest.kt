package io.github.andrepaim.libretto.ai

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

/** OpenAI's words are fixed: a change here must be a decision, not an accident. */
class ChatGptWordingTest {
    @Test fun `the labels are OpenAI's, word for word`() {
        assertEquals("Continue with ChatGPT", ChatGptWording.CONTINUE_WITH_CHATGPT)
        assertEquals("Using ChatGPT plan", ChatGptWording.USING_CHATGPT_PLAN)
        assertEquals("Manage usage", ChatGptWording.MANAGE_USAGE)
    }

    @Test fun `the links are https addresses`() {
        listOf(ChatGptWording.MANAGE_USAGE_URL).forEach { assertEquals("https", it.toHttpUrl().scheme) }
    }
}
