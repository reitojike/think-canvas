package com.thinkcanvas.board

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardActionsOwnerTest {
    @Test fun retiredDialogCannotConsumeReplacementForSameBoard() {
        val owner = BoardActionsOwner()
        owner.open(1L)
        val retired = checkNotNull(owner.current)
        owner.open(2L)
        assertSame(retired, owner.current)
        assertTrue(owner.retire(retired))
        owner.open(1L)
        val replacement = checkNotNull(owner.current)
        assertNotSame(retired, replacement)
        assertFalse(owner.retire(retired))
        assertSame(replacement, owner.current)
        assertTrue(owner.retire(replacement))
        assertNull(owner.current)
        assertFalse(owner.retire(replacement))
    }
}
