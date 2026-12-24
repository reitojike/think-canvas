package com.thinkcanvas.canvas

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorExitTest {
    private val original = TextElement(id = "note", text = "Original", x = 12f, y = 34f)
    private val edit = Draft(original.id, original.x, original.y, original.text)

    @Test fun newEmptyInputClosesEvenAfterKindOrColorChoiceButWhitespaceNeedsConfirmation() {
        val empty = Draft(null, 12f, 34f, kind = TextKind.TITLE, color = TextColor.VERMILION)
        assertFalse(empty.hasUncommittedChanges(null))
        assertTrue(empty.copy(text = " ").hasUncommittedChanges(null))
        assertTrue(empty.copy(text = "note").hasUncommittedChanges(null))
    }

    @Test fun existingEditChecksContentKindAndColorAndAcceptsRevertedChanges() {
        assertFalse(edit.hasUncommittedChanges(original))
        assertTrue(edit.copy(text = "").hasUncommittedChanges(original))
        assertTrue(edit.copy(kind = TextKind.TITLE).hasUncommittedChanges(original))
        assertTrue(edit.copy(color = TextColor.VERMILION).hasUncommittedChanges(original))
        assertFalse(edit.copy(text = "changed").copy(text = original.text).hasUncommittedChanges(original))
        assertFalse(edit.hasUncommittedChanges(original.copy(x = 99f, y = -5f)))
    }

    /**
     * Android の NeutralInteractionTest の3件（空の新規・未変更の既存、空白だけの新規、元に戻した既存）が
     * Back で使う確認要否の判定を、同じ入力で固定する。Back の経路・確認画面・Room は Android 側に残す。
     */
    @Test fun neutralInteractionInputsDecideConfirmationLikeTheirAndroidScenarios() {
        val note = TextElement(id = "neutral-note", text = "Original note", x = 500f, y = 1200f)
        val blankNew = Draft(null, 120f, 340f)
        val unchangedExisting = Draft(note.id, note.x, note.y, note.text, note.kind, note.color)
        assertFalse(blankNew.hasUncommittedChanges(null))
        assertFalse(unchangedExisting.hasUncommittedChanges(note))

        assertTrue(blankNew.copy(text = "   \n").hasUncommittedChanges(null))

        val temporary = unchangedExisting.copy(text = "Temporary")
        assertTrue(temporary.hasUncommittedChanges(note))
        val reverted = temporary.copy(text = note.text)
        assertFalse(reverted.hasUncommittedChanges(note))
        assertEquals(unchangedExisting.sessionId, reverted.sessionId)
    }

    @Test fun regionNameCanBeClearedAndRevertedWithoutChangingEditorIdentity() {
        val region = RegionNameDraft("region", "Cluster")
        assertFalse(region.hasUncommittedChanges)
        val cleared = region.copy(name = "")
        assertTrue(cleared.hasUncommittedChanges)
        assertEquals(region.sessionId, cleared.sessionId)
        assertFalse(cleared.copy(name = region.originalName).hasUncommittedChanges)
        assertFalse(RegionNameDraft("new-region", "").hasUncommittedChanges)
    }
}
