package com.tvtextor.app.core

/**
 * Delta-based Undo/Redo history manager with coalescing and memory limits.
 * Stores only changed substrings (before/after) instead of full document snapshots,
 * keeping RAM consumption low even on Android TV boxes with large files.
 */
class UndoRedoManager(
    private val maxOperations: Int = 100,
    private val maxTotalChars: Int = 512_000,
    private val coalesceWindowMs: Long = 800L
) {
    data class TextEdit(
        val start: Int,
        val before: String,
        val after: String,
        val cursorBefore: Int,
        val cursorAfter: Int,
        val timestampMs: Long
    ) {
        val charCost: Int
            get() = before.length + after.length
    }

    private val undoStack = ArrayDeque<TextEdit>()
    private val redoStack = ArrayDeque<TextEdit>()

    private var currentVersionId: Long = 0L
    private var savedVersionId: Long = 0L
    private var totalTrackedChars: Int = 0
    private var nextVersionId: Long = 1L

    // Parallel version IDs so saved state tracks exact undo/redo position accurately
    private val undoVersions = ArrayDeque<Long>()
    private val redoVersions = ArrayDeque<Long>()

    var forceBreakCoalesce: Boolean = false
        private set

    val canUndo: Boolean
        get() = undoStack.isNotEmpty()

    val canRedo: Boolean
        get() = redoStack.isNotEmpty()

    val undoCount: Int
        get() = undoStack.size

    val redoCount: Int
        get() = redoStack.size

    val isModified: Boolean
        get() = currentVersionId != savedVersionId

    fun breakCoalesce() {
        forceBreakCoalesce = true
    }

    fun markSaved() {
        savedVersionId = currentVersionId
        forceBreakCoalesce = true
    }

    fun clear(markAsSaved: Boolean = true) {
        undoStack.clear()
        redoStack.clear()
        undoVersions.clear()
        redoVersions.clear()
        totalTrackedChars = 0
        forceBreakCoalesce = false
        currentVersionId = 0L
        if (markAsSaved) {
            savedVersionId = 0L
        } else {
            savedVersionId = -1L
        }
    }

    fun recordEdit(
        start: Int,
        before: String,
        after: String,
        cursorBefore: Int = start + before.length,
        cursorAfter: Int = start + after.length,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (before == after) return

        // Any new edit clears the redo branch
        while (redoStack.isNotEmpty()) {
            totalTrackedChars -= redoStack.removeLast().charCost
            redoVersions.removeLast()
        }

        val last = undoStack.lastOrNull()
        val canCoalesce = !forceBreakCoalesce && last != null && canMergeEdits(last, start, before, after, timestampMs)
        forceBreakCoalesce = false

        if (canCoalesce) {
            val prev = last!!
            val merged = mergeEdits(prev, start, before, after, cursorAfter, timestampMs)
            undoStack.removeLast()
            totalTrackedChars -= prev.charCost
            undoStack.addLast(merged)
            totalTrackedChars += merged.charCost
            // Keep same version id if previous wasn't the saved version; otherwise advance
            if (undoVersions.lastOrNull() == savedVersionId) {
                currentVersionId = nextVersionId++
                undoVersions.removeLast()
                undoVersions.addLast(currentVersionId)
            }
        } else {
            val edit = TextEdit(
                start = start,
                before = before,
                after = after,
                cursorBefore = cursorBefore,
                cursorAfter = cursorAfter,
                timestampMs = timestampMs
            )
            undoStack.addLast(edit)
            totalTrackedChars += edit.charCost
            currentVersionId = nextVersionId++
            undoVersions.addLast(currentVersionId)
        }

        enforceLimits()
    }

    fun undo(): TextEdit? {
        if (undoStack.isEmpty()) return null
        forceBreakCoalesce = true
        val edit = undoStack.removeLast()
        val versionAfter = undoVersions.removeLast()
        redoStack.addLast(edit)
        redoVersions.addLast(versionAfter)
        currentVersionId = undoVersions.lastOrNull() ?: 0L
        return edit
    }

    fun redo(): TextEdit? {
        if (redoStack.isEmpty()) return null
        forceBreakCoalesce = true
        val edit = redoStack.removeLast()
        val versionAfter = redoVersions.removeLast()
        undoStack.addLast(edit)
        undoVersions.addLast(versionAfter)
        currentVersionId = versionAfter
        return edit
    }

    private fun canMergeEdits(
        prev: TextEdit,
        start: Int,
        before: String,
        after: String,
        timestampMs: Long
    ): Boolean {
        if (timestampMs - prev.timestampMs > coalesceWindowMs) return false

        // Consecutive single-character typing (non-whitespace/newline)
        val isPrevTyping = prev.before.isEmpty() && prev.after.isNotEmpty() && !isWordBoundaryChar(prev.after.last())
        val isCurrTyping = before.isEmpty() && after.length == 1 && !isWordBoundaryChar(after[0])
        if (isPrevTyping && isCurrTyping && start == prev.start + prev.after.length) {
            return true
        }

        // Consecutive single-character backspace
        val isPrevBackspace = prev.after.isEmpty() && prev.before.isNotEmpty() && !isWordBoundaryChar(prev.before.first())
        val isCurrBackspace = after.isEmpty() && before.length == 1 && !isWordBoundaryChar(before[0])
        if (isPrevBackspace && isCurrBackspace && start + 1 == prev.start) {
            return true
        }

        return false
    }

    private fun mergeEdits(
        prev: TextEdit,
        start: Int,
        before: String,
        after: String,
        cursorAfter: Int,
        timestampMs: Long
    ): TextEdit {
        return if (prev.before.isEmpty() && before.isEmpty()) {
            prev.copy(
                after = prev.after + after,
                cursorAfter = cursorAfter,
                timestampMs = timestampMs
            )
        } else {
            prev.copy(
                start = start,
                before = before + prev.before,
                cursorAfter = cursorAfter,
                timestampMs = timestampMs
            )
        }
    }

    private fun isWordBoundaryChar(c: Char): Boolean {
        return c == ' ' || c == '\n' || c == '\r' || c == '\t'
    }

    private fun enforceLimits() {
        while (undoStack.size > maxOperations || (totalTrackedChars > maxTotalChars && undoStack.size > 1)) {
            val dropped = undoStack.removeFirst()
            undoVersions.removeFirst()
            totalTrackedChars -= dropped.charCost
        }
    }
}
