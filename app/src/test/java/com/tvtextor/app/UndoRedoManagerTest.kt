package com.tvtextor.app

import com.tvtextor.app.core.UndoRedoManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoRedoManagerTest {

    @Test
    fun undoRedo_singleAndMultipleEdits() {
        val mgr = UndoRedoManager()
        assertFalse(mgr.canUndo)
        assertFalse(mgr.canRedo)
        assertFalse(mgr.isModified)

        mgr.recordEdit(0, "", "Привет", 0, 6, timestampMs = 1000L)
        assertTrue(mgr.canUndo)
        assertTrue(mgr.isModified)

        mgr.breakCoalesce()
        mgr.recordEdit(6, "", " мир", 6, 10, timestampMs = 2000L)
        assertEquals(2, mgr.undoCount)

        val undo1 = mgr.undo()
        assertNotNull(undo1)
        assertEquals(" мир", undo1!!.after)
        assertEquals("", undo1.before)
        assertTrue(mgr.canRedo)
        assertTrue(mgr.isModified)

        val undo2 = mgr.undo()
        assertNotNull(undo2)
        assertEquals("Привет", undo2!!.after)
        assertFalse(mgr.canUndo)
        assertFalse(mgr.isModified)

        val redo1 = mgr.redo()
        assertNotNull(redo1)
        assertEquals("Привет", redo1!!.after)
        assertTrue(mgr.isModified)

        val redo2 = mgr.redo()
        assertNotNull(redo2)
        assertEquals(" мир", redo2!!.after)
        assertFalse(mgr.canRedo)
    }

    @Test
    fun coalescing_mergesConsecutiveTypingWithinWindow() {
        val mgr = UndoRedoManager(coalesceWindowMs = 800L)
        mgr.recordEdit(0, "", "H", 0, 1, timestampMs = 1000L)
        mgr.recordEdit(1, "", "e", 1, 2, timestampMs = 1200L)
        mgr.recordEdit(2, "", "l", 2, 3, timestampMs = 1400L)
        mgr.recordEdit(3, "", "l", 3, 4, timestampMs = 1600L)
        mgr.recordEdit(4, "", "o", 4, 5, timestampMs = 1800L)

        assertEquals(1, mgr.undoCount)
        val edit = mgr.undo()
        assertEquals("Hello", edit!!.after)
    }

    @Test
    fun coalescing_breaksOnSpaceAndNewline() {
        val mgr = UndoRedoManager(coalesceWindowMs = 800L)
        mgr.recordEdit(0, "", "a", 0, 1, timestampMs = 1000L)
        mgr.recordEdit(1, "", " ", 1, 2, timestampMs = 1100L)
        mgr.recordEdit(2, "", "b", 2, 3, timestampMs = 1200L)
        assertEquals(3, mgr.undoCount)
    }

    @Test
    fun coalescing_mergesConsecutiveBackspaces() {
        val mgr = UndoRedoManager(coalesceWindowMs = 800L)
        mgr.recordEdit(4, "o", "", 5, 4, timestampMs = 1000L)
        mgr.recordEdit(3, "l", "", 4, 3, timestampMs = 1150L)
        mgr.recordEdit(2, "l", "", 3, 2, timestampMs = 1300L)
        assertEquals(1, mgr.undoCount)
        val undone = mgr.undo()
        assertEquals(2, undone!!.start)
        assertEquals("llo", undone.before)
        assertEquals("", undone.after)
    }

    @Test
    fun markSaved_tracksModifiedAcrossUndoAndRedo() {
        val mgr = UndoRedoManager()
        mgr.recordEdit(0, "", "Первое", 0, 6, timestampMs = 1000L)
        mgr.markSaved()
        assertFalse(mgr.isModified)

        mgr.recordEdit(6, "", " второе", 6, 13, timestampMs = 2000L)
        assertTrue(mgr.isModified)

        mgr.undo()
        assertFalse(mgr.isModified)

        mgr.redo()
        assertTrue(mgr.isModified)
    }

    @Test
    fun newEditClearsRedoStack() {
        val mgr = UndoRedoManager()
        mgr.recordEdit(0, "", "A", 0, 1, timestampMs = 1000L)
        mgr.undo()
        assertTrue(mgr.canRedo)

        mgr.recordEdit(0, "", "B", 0, 1, timestampMs = 2000L)
        assertFalse(mgr.canRedo)
        assertNull(mgr.redo())
    }

    @Test
    fun enforcesMaxOperationsLimit() {
        val mgr = UndoRedoManager(maxOperations = 5)
        for (i in 0 until 10) {
            mgr.breakCoalesce()
            mgr.recordEdit(i, "", "x", i, i + 1, timestampMs = i * 2000L)
        }
        assertEquals(5, mgr.undoCount)
    }
}
