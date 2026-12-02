package io.github.andrepaim.libretto.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackStackTest {
    @Test fun startsAtHome() {
        assertEquals(listOf(Screen.Home), BackStack().entries)
        assertEquals(Screen.Home, BackStack().current)
    }

    @Test fun forwardAndBack() {
        val stack = BackStack()
        stack.open(Screen.Book)
        stack.open(Screen.Player)
        stack.open(Screen.Reader)
        assertEquals(listOf(Screen.Home, Screen.Book, Screen.Player, Screen.Reader), stack.entries)
        assertTrue(stack.back())
        assertEquals(Screen.Player, stack.current)
        assertTrue(stack.back())
        assertTrue(stack.back())
        assertEquals(Screen.Home, stack.current)
    }

    @Test fun backAtHomeLeavesTheAppToTheSystem() {
        val stack = BackStack()
        assertFalse(stack.back())
        assertEquals(listOf(Screen.Home), stack.entries)
    }

    @Test fun openingTheScreenOnTopDoesNothing() {
        val stack = BackStack()
        stack.open(Screen.Player)
        stack.open(Screen.Player)
        assertEquals(listOf(Screen.Home, Screen.Player), stack.entries)
    }

    @Test fun openingAScreenAlreadyInTheStackReturnsToIt() {
        // Player, then Reader, then the reader's way back to the player: no second player.
        val stack = BackStack()
        stack.open(Screen.Player)
        stack.open(Screen.Reader)
        stack.open(Screen.Player)
        assertEquals(listOf(Screen.Home, Screen.Player), stack.entries)
    }

    @Test fun homeIsAlwaysTheRoot() {
        val stack = BackStack()
        stack.open(Screen.Book)
        stack.open(Screen.Home)
        assertEquals(listOf(Screen.Home), stack.entries)
    }

    @Test fun survivesBeingSavedAndRestored() {
        val stack = BackStack()
        stack.open(Screen.Book)
        stack.open(Screen.Reader)
        val restored = BackStack.restore(stack.save())
        assertEquals(stack.entries, restored.entries)
    }

    @Test fun aTabReplacesWhatWasOverHomeAndBackReturnsHome() {
        val stack = BackStack()
        stack.tab(Screen.Search)
        stack.open(Screen.Work)
        stack.tab(Screen.MyBooks)
        assertEquals(listOf(Screen.Home, Screen.MyBooks), stack.entries)
        stack.tab(Screen.Home)
        assertEquals(listOf(Screen.Home), stack.entries)
    }

    @Test fun theTabIsTheBottomScreenOverHome() {
        val stack = BackStack()
        assertEquals(Screen.Home, stack.tab)
        stack.tab(Screen.Search)
        stack.open(Screen.Work)
        stack.open(Screen.Player)
        assertEquals(Screen.Search, stack.tab)
        assertTrue(Screen.Search.isTab && Screen.MyBooks.isTab && Screen.Home.isTab && !Screen.Work.isTab)
    }

    @Test fun aSavedStackThatMakesNoSenseRestoresToHome() {
        assertEquals(listOf(Screen.Home), BackStack.restore(listOf("Nowhere")).entries)
        assertEquals(listOf(Screen.Home), BackStack.restore(listOf("Book", "Home")).entries)
        assertEquals(listOf(Screen.Home), BackStack.restore(emptyList()).entries)
    }
}
