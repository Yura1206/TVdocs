package com.tvtextor.app.editor

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.text.Selection
import android.util.AttributeSet
import android.view.ActionMode
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.appcompat.widget.AppCompatEditText
import com.tvtextor.app.core.SelectionHelper
import kotlin.math.max
import kotlin.math.min

/**
 * Native Android TV EditText designed for seamless dual control:
 * - Standard TV D-pad remote (cursor navigation, dedicated Selection Mode, Context Menu on long-press OK or MENU)
 * - Air Mouse / USB mouse (unmodified native pointer, drag selection, double-click word, right-click context menu)
 * - System soft keyboard (disables fullscreen extract UI so document stays visible in landscape)
 * - Physical USB/Bluetooth keyboards (standard typing + Ctrl shortcuts)
 */
class TvEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle
) : AppCompatEditText(context, attrs, defStyleAttr) {

    var isSelectionMode: Boolean = false
        private set

    var selectionAnchor: Int = 0
        private set

    var selectionFocus: Int = 0
        private set

    private var preferredCursorX: Float = -1f
    private var trackingCenterOrEnter: Boolean = false
    private var trackingDpadLeft: Boolean = false
    private var trackingDpadRight: Boolean = false
    private var activeActionMode: ActionMode? = null
    private var lastReportedSelStart: Int = -1
    private var lastReportedSelEnd: Int = -1
    private val cachedImm: InputMethodManager? =
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    private val screenLoc = IntArray(2)
    private val windowVisibleRect = Rect()

    var onSelectionModeChanged: ((Boolean) -> Unit)? = null
    var onCursorOrSelectionChanged: ((selStart: Int, selEnd: Int) -> Unit)? = null
    var onOpenContextMenuRequested: (() -> Unit)? = null
    var onFocusSelectionBannerRequested: (() -> Unit)? = null
    var onFocusToolbarCopyRequested: (() -> Unit)? = null
    var onExitEditorToToolbar: (() -> Unit)? = null
    var onShortcutUndo: (() -> Unit)? = null
    var onShortcutRedo: (() -> Unit)? = null
    var onShortcutSave: (() -> Unit)? = null
    var onShortcutOpen: (() -> Unit)? = null
    var onShortcutNew: (() -> Unit)? = null
    var onShortcutCopy: (() -> Unit)? = null
    var onShortcutCut: (() -> Unit)? = null
    var onShortcutPaste: (() -> Unit)? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isCursorVisible = true
        // Prevent Air Mouse clicks/drags from popping up the soft keyboard automatically;
        // pressing OK on the remote calls showSystemKeyboard() explicitly.
        showSoftInputOnFocus = false
        // Prevent Android TV landscape IME from covering the entire document with a fullscreen box
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        // Force floating system Cut/Copy/Paste menu to appear BELOW the selected text
        // so it never overlaps our toolbar when selecting on the first lines.
        val belowCallback = BelowSelectionActionModeCallback()
        customSelectionActionModeCallback = belowCallback
        customInsertionActionModeCallback = belowCallback
    }

    /**
     * Keeps native Air Mouse text selection intact while hiding Android's floating ActionMode menu
     * (menu is cleared so no buttons appear; returning true prevents EditText from clearing selection).
     */
    private inner class BelowSelectionActionModeCallback : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            activeActionMode = mode
            menu?.clear()
            if (hasTextSelection() && !isSelectionMode) {
                hideSystemKeyboard()
            }
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            menu?.clear()
            return false
        }

        override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean = false

        override fun onDestroyActionMode(mode: ActionMode?) {
            if (activeActionMode === mode) {
                activeActionMode = null
            }
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (selStart == selEnd && !isSelectionMode && activeActionMode != null) {
            val mode = activeActionMode
            activeActionMode = null
            mode?.finish()
        }
        if (selStart != lastReportedSelStart || selEnd != lastReportedSelEnd) {
            lastReportedSelStart = selStart
            lastReportedSelEnd = selEnd
            onCursorOrSelectionChanged?.invoke(selStart, selEnd)
        }
    }

    fun isMovingLeftEdge(): Boolean {
        return isSelectionMode && selectionFocus < selectionAnchor
    }

    /**
     * Swaps the fixed anchor and moving focus end of the current selection,
     * allowing the user to expand or shrink the selection from either side with D-pad.
     */
    fun swapSelectionAnchor() {
        val len = text?.length ?: 0
        if (len == 0) return
        val s = selectionStart.coerceIn(0, len)
        val e = selectionEnd.coerceIn(0, len)
        if (!isSelectionMode) {
            selectionAnchor = max(s, e)
            selectionFocus = min(s, e)
            isSelectionMode = true
            onSelectionModeChanged?.invoke(true)
        } else {
            val oldAnchor = selectionAnchor.coerceIn(0, len)
            val oldFocus = selectionFocus.coerceIn(0, len)
            selectionAnchor = oldFocus
            selectionFocus = oldAnchor
        }
        preferredCursorX = -1f
        val content = editableText
        if (content != null) {
            Selection.setSelection(content, selectionAnchor, selectionFocus)
        }
        onCursorOrSelectionChanged?.invoke(selectionStart.coerceAtLeast(0), selectionEnd.coerceAtLeast(0))
    }

    fun startSelectionMode() {
        val len = text?.length ?: 0
        val start = selectionStart.coerceIn(0, len)
        val end = selectionEnd.coerceIn(0, len)
        selectionAnchor = start
        selectionFocus = end
        if (!isSelectionMode) {
            isSelectionMode = true
            onSelectionModeChanged?.invoke(true)
        }
        onCursorOrSelectionChanged?.invoke(start, end)
    }

    fun stopSelectionMode(collapseSelection: Boolean = false) {
        val wasActive = isSelectionMode
        isSelectionMode = false
        if (collapseSelection) {
            val len = text?.length ?: 0
            val target = selectionFocus.coerceIn(0, len)
            setSelection(target)
        }
        if (wasActive) {
            onSelectionModeChanged?.invoke(false)
        }
        onCursorOrSelectionChanged?.invoke(selectionStart.coerceAtLeast(0), selectionEnd.coerceAtLeast(0))
    }

    fun selectCurrentWord(): Boolean {
        val content = text ?: return false
        val cursor = selectionEnd.coerceAtLeast(0)
        val range = SelectionHelper.findWordBounds(content, cursor) ?: return false
        selectionAnchor = range.first
        selectionFocus = range.last + 1
        Selection.setSelection(content, selectionAnchor, selectionFocus)
        if (!isSelectionMode) {
            isSelectionMode = true
            onSelectionModeChanged?.invoke(true)
        }
        onCursorOrSelectionChanged?.invoke(selectionAnchor, selectionFocus)
        return true
    }

    fun selectCurrentLine(): Boolean {
        val content = text ?: return false
        val range = SelectionHelper.findLineBounds(content, selectionEnd.coerceAtLeast(0))
        if (range.isEmpty()) return false
        selectionAnchor = range.first
        selectionFocus = range.last + 1
        Selection.setSelection(content, selectionAnchor, selectionFocus)
        if (!isSelectionMode) {
            isSelectionMode = true
            onSelectionModeChanged?.invoke(true)
        }
        onCursorOrSelectionChanged?.invoke(selectionAnchor, selectionFocus)
        return true
    }

    fun selectAllText() {
        val content = text ?: return
        val len = content.length
        selectionAnchor = 0
        selectionFocus = len
        Selection.setSelection(content, 0, len)
        if (len > 0 && !isSelectionMode) {
            isSelectionMode = true
            onSelectionModeChanged?.invoke(true)
        }
        onCursorOrSelectionChanged?.invoke(0, len)
    }

    fun clearTextSelection() {
        val len = text?.length ?: 0
        val pos = max(selectionStart, selectionEnd).coerceIn(0, len)
        selectionAnchor = pos
        selectionFocus = pos
        setSelection(pos)
        if (isSelectionMode) {
            isSelectionMode = false
            onSelectionModeChanged?.invoke(false)
        }
        onCursorOrSelectionChanged?.invoke(pos, pos)
    }

    fun hasTextSelection(): Boolean {
        val s = selectionStart
        val e = selectionEnd
        return s >= 0 && e >= 0 && s != e
    }

    fun getSelectedText(): String {
        val content = text ?: return ""
        val s = selectionStart.coerceIn(0, content.length)
        val e = selectionEnd.coerceIn(0, content.length)
        val lo = min(s, e)
        val hi = max(s, e)
        if (lo == hi) return ""
        return content.subSequence(lo, hi).toString()
    }

    fun replaceSelectionWith(replacement: CharSequence) {
        val content = editableText ?: return
        val len = content.length
        val s = selectionStart.coerceIn(0, len)
        val e = selectionEnd.coerceIn(0, len)
        val lo = min(s, e)
        val hi = max(s, e)
        content.replace(lo, hi, replacement)
        val newPos = (lo + replacement.length).coerceIn(0, content.length)
        setSelection(newPos)
        selectionAnchor = newPos
        selectionFocus = newPos
        if (isSelectionMode) {
            isSelectionMode = false
            onSelectionModeChanged?.invoke(false)
        }
        preferredCursorX = -1f
    }

    fun deleteSelection(): Boolean {
        if (!hasTextSelection()) return false
        replaceSelectionWith("")
        return true
    }

    fun showSystemKeyboard() {
        if (!hasFocus()) {
            requestFocus()
        }
        // Pass flags=0 on direct user OK press for faster IME display on Android TV keyboards
        val imm = cachedImm ?: (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
        imm?.showSoftInput(this, 0)
    }

    fun hideSystemKeyboard() {
        val imm = cachedImm ?: (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    fun moveCursorLeft(extendSelection: Boolean = isSelectionMode) {
        val content = editableText ?: return
        val current = getActiveOffset(content.length)
        val target = (current - 1).coerceAtLeast(0)
        preferredCursorX = -1f
        applyCursorMove(content, target, extendSelection)
    }

    fun moveCursorRight(extendSelection: Boolean = isSelectionMode) {
        val content = editableText ?: return
        val current = getActiveOffset(content.length)
        val target = (current + 1).coerceAtMost(content.length)
        preferredCursorX = -1f
        applyCursorMove(content, target, extendSelection)
    }

    fun moveCursorUp(extendSelection: Boolean = isSelectionMode) {
        val content = editableText ?: return
        val textLayout = layout
        if (textLayout == null) {
            if (!extendSelection) {
                onExitEditorToToolbar?.invoke()
            }
            return
        }
        val current = getActiveOffset(content.length)
        val currentLine = textLayout.getLineForOffset(current)
        if (currentLine == 0 && !extendSelection) {
            preferredCursorX = -1f
            onExitEditorToToolbar?.invoke()
            return
        }
        // If leaving an empty trailing line by pressing UP, remove that empty line
        if (!extendSelection && currentLine > 0 && currentLine == textLayout.lineCount - 1) {
            val lineStart = textLayout.getLineStart(currentLine)
            val lineEnd = textLayout.getLineEnd(currentLine)
            if (lineStart > 0 && lineStart == lineEnd && content[lineStart - 1] == '\n') {
                preferredCursorX = -1f
                val deleteStart = lineStart - 1
                content.delete(deleteStart, content.length)
                val targetPos = deleteStart.coerceIn(0, content.length)
                selectionAnchor = targetPos
                selectionFocus = targetPos
                Selection.setSelection(content, targetPos)
                onCursorOrSelectionChanged?.invoke(targetPos, targetPos)
                return
            }
        }
        if (preferredCursorX < 0f) {
            preferredCursorX = textLayout.getPrimaryHorizontal(current)
        }
        val target = if (currentLine > 0) {
            textLayout.getOffsetForHorizontal(currentLine - 1, preferredCursorX)
        } else {
            0
        }
        applyCursorMove(content, target.coerceIn(0, content.length), extendSelection)
    }

    fun moveCursorDown(extendSelection: Boolean = isSelectionMode) {
        val content = editableText ?: return
        val textLayout = layout
        if (textLayout == null) {
            if (!extendSelection) {
                content.append("\n")
                val endPos = content.length
                selectionAnchor = endPos
                selectionFocus = endPos
                Selection.setSelection(content, endPos)
                onCursorOrSelectionChanged?.invoke(endPos, endPos)
            }
            return
        }
        val current = getActiveOffset(content.length)
        val currentLine = textLayout.getLineForOffset(current)
        if (currentLine >= textLayout.lineCount - 1 && !extendSelection) {
            // At the bottom of the document: add a new paragraph line on DPAD_DOWN
            preferredCursorX = -1f
            content.append("\n")
            val endPos = content.length
            selectionAnchor = endPos
            selectionFocus = endPos
            Selection.setSelection(content, endPos)
            scrollTo(0, 0)
            onCursorOrSelectionChanged?.invoke(endPos, endPos)
            return
        }
        if (preferredCursorX < 0f) {
            preferredCursorX = textLayout.getPrimaryHorizontal(current)
        }
        val target = if (currentLine < textLayout.lineCount - 1) {
            textLayout.getOffsetForHorizontal(currentLine + 1, preferredCursorX)
        } else {
            content.length
        }
        applyCursorMove(content, target.coerceIn(0, content.length), extendSelection)
    }

    private fun getActiveOffset(maxLen: Int): Int {
        return if (isSelectionMode) {
            selectionFocus.coerceIn(0, maxLen)
        } else {
            val end = selectionEnd
            if (end >= 0) end.coerceIn(0, maxLen) else maxLen
        }
    }

    private fun applyCursorMove(content: android.text.Editable, target: Int, extendSelection: Boolean) {
        if (extendSelection) {
            selectionFocus = target
            Selection.setSelection(content, selectionAnchor.coerceIn(0, content.length), target)
        } else {
            selectionAnchor = target
            selectionFocus = target
            Selection.setSelection(content, target)
        }
        onCursorOrSelectionChanged?.invoke(selectionStart.coerceAtLeast(0), selectionEnd.coerceAtLeast(0))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Hardware keyboard Ctrl shortcuts
        if (event.isCtrlPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_Z -> {
                    if (event.isShiftPressed) onShortcutRedo?.invoke() else onShortcutUndo?.invoke()
                    return true
                }
                KeyEvent.KEYCODE_Y -> {
                    onShortcutRedo?.invoke()
                    return true
                }
                KeyEvent.KEYCODE_S -> {
                    onShortcutSave?.invoke()
                    return true
                }
                KeyEvent.KEYCODE_O -> {
                    onShortcutOpen?.invoke()
                    return true
                }
                KeyEvent.KEYCODE_N -> {
                    onShortcutNew?.invoke()
                    return true
                }
                KeyEvent.KEYCODE_A -> {
                    selectAllText()
                    return true
                }
                KeyEvent.KEYCODE_C -> {
                    onShortcutCopy?.invoke()
                    return true
                }
                KeyEvent.KEYCODE_X -> {
                    onShortcutCut?.invoke()
                    return true
                }
                KeyEvent.KEYCODE_V -> {
                    onShortcutPaste?.invoke()
                    return true
                }
            }
        }

        // Shift + Arrow keys from physical keyboard extend selection naturally
        val shiftSelect = event.isShiftPressed || isSelectionMode

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (isSelectionMode && hasTextSelection() && !event.isShiftPressed) {
                    if (event.repeatCount == 0) {
                        event.startTracking()
                        trackingDpadLeft = true
                    }
                    return true
                }
                if (event.isShiftPressed && !isSelectionMode) startSelectionMode()
                moveCursorLeft(extendSelection = shiftSelect)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (isSelectionMode && hasTextSelection() && !event.isShiftPressed) {
                    if (event.repeatCount == 0) {
                        event.startTracking()
                        trackingDpadRight = true
                    }
                    return true
                }
                if (event.isShiftPressed && !isSelectionMode) startSelectionMode()
                moveCursorRight(extendSelection = shiftSelect)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event.isShiftPressed && !isSelectionMode) startSelectionMode()
                moveCursorUp(extendSelection = shiftSelect)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.isShiftPressed && !isSelectionMode) startSelectionMode()
                moveCursorDown(extendSelection = shiftSelect)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER -> {
                if (event.repeatCount == 0) {
                    event.startTracking()
                    trackingCenterOrEnter = true
                }
                return true
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // Physical full keyboard Enter inserts a newline; TV remote Enter behaves like OK
                if (isRemoteNonAlphaDevice(event)) {
                    if (event.repeatCount == 0) {
                        event.startTracking()
                        trackingCenterOrEnter = true
                    }
                    return true
                }
                preferredCursorX = -1f
                if (isSelectionMode) {
                    isSelectionMode = false
                    onSelectionModeChanged?.invoke(false)
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_MENU -> {
                onOpenContextMenuRequested?.invoke()
                return true
            }
            KeyEvent.KEYCODE_TAB -> {
                if (isSelectionMode && hasTextSelection()) {
                    swapSelectionAnchor()
                    return true
                }
            }
            KeyEvent.KEYCODE_ESCAPE -> {
                if (isSelectionMode) {
                    stopSelectionMode(collapseSelection = true)
                } else {
                    onExitEditorToToolbar?.invoke()
                }
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (event.repeatCount == 0) {
                    event.startTracking()
                }
                return true
            }
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> {
                preferredCursorX = -1f
                val handled = super.onKeyDown(keyCode, event)
                if (isSelectionMode && !hasTextSelection()) {
                    isSelectionMode = false
                    onSelectionModeChanged?.invoke(false)
                }
                return handled
            }
        }

        preferredCursorX = -1f
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            (keyCode == KeyEvent.KEYCODE_ENTER && isRemoteNonAlphaDevice(event))
        ) {
            trackingCenterOrEnter = false
            onOpenContextMenuRequested?.invoke()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && trackingDpadRight && isSelectionMode && hasTextSelection()) {
            trackingDpadRight = false
            onFocusSelectionBannerRequested?.invoke()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && trackingDpadLeft && isSelectionMode && hasTextSelection()) {
            trackingDpadLeft = false
            onFocusToolbarCopyRequested?.invoke()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            (keyCode == KeyEvent.KEYCODE_ENTER && isRemoteNonAlphaDevice(event))
        ) {
            val wasShortPress = trackingCenterOrEnter && !event.isCanceled
            trackingCenterOrEnter = false
            if (wasShortPress) {
                if (isSelectionMode) {
                    onOpenContextMenuRequested?.invoke()
                } else {
                    showSystemKeyboard()
                }
            }
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (!event.isCanceled) {
                if (isSelectionMode) {
                    stopSelectionMode(collapseSelection = true)
                } else {
                    activeActionMode?.let {
                        activeActionMode = null
                        it.finish()
                    }
                    onExitEditorToToolbar?.invoke()
                }
                return true
            }
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            val wasShortPress = trackingDpadLeft && !event.isCanceled
            trackingDpadLeft = false
            if (wasShortPress && isSelectionMode && hasTextSelection()) {
                moveCursorLeft(extendSelection = true)
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            val wasShortPress = trackingDpadRight && !event.isCanceled
            trackingDpadRight = false
            if (wasShortPress && isSelectionMode && hasTextSelection()) {
                moveCursorRight(extendSelection = true)
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_MENU
        ) {
            return true
        }

        return super.onKeyUp(keyCode, event)
    }

    fun finishActiveActionMode() {
        val mode = activeActionMode ?: return
        activeActionMode = null
        try {
            mode.finish()
        } catch (_: Exception) {
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Right click from Air Mouse / USB mouse opens TV context menu
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            preferredCursorX = -1f
            if (event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                requestFocus()
                onOpenContextMenuRequested?.invoke()
                return true
            }
            // Clicking with Air Mouse cleanly leaves remote D-pad Selection Mode so drag selection feels like PC
            if (isSelectionMode) {
                isSelectionMode = false
                onSelectionModeChanged?.invoke(false)
            }
        }
        val handled = super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (hasTextSelection() && !isSelectionMode) {
                hideSystemKeyboard()
            } else if (!hasTextSelection() && !isSelectionMode) {
                finishActiveActionMode()
            }
        }
        return handled
    }

    /**
     * Computes the screen-space anchor rectangle of the current selection so a floating
     * action bar can be positioned directly below the selected line and handles.
     */
    fun getSelectionScreenBounds(): Rect? {
        val textLayout = layout ?: return null
        val content = text ?: return null
        val len = content.length
        val lo = min(selectionStart.coerceIn(0, len), selectionEnd.coerceIn(0, len))
        val hi = max(selectionStart.coerceIn(0, len), selectionEnd.coerceIn(0, len))
        if (lo == hi) return null

        val startLine = textLayout.getLineForOffset(lo)
        val endLine = textLayout.getLineForOffset(hi)

        val leftLocal = if (startLine == endLine) {
            (textLayout.getPrimaryHorizontal(lo) + paddingLeft).toInt()
        } else {
            paddingLeft
        }
        val rightLocal = if (startLine == endLine) {
            (textLayout.getPrimaryHorizontal(hi) + paddingLeft).toInt()
        } else {
            (textLayout.getLineRight(endLine) + paddingLeft).toInt()
        }
        val topLocal = textLayout.getLineTop(startLine) + paddingTop - scrollY
        val bottomLocal = textLayout.getLineBottom(endLine) + paddingTop - scrollY

        getLocationOnScreen(screenLoc)
        return Rect(
            screenLoc[0] + min(leftLocal, rightLocal),
            screenLoc[1] + topLocal,
            screenLoc[0] + max(leftLocal, rightLocal),
            screenLoc[1] + bottomLocal
        )
    }

    private fun isRemoteNonAlphaDevice(event: KeyEvent): Boolean {
        val device = event.device ?: return true
        val type = device.keyboardType
        return type != KeyCharacterMap.ALPHA
    }

    /**
     * Scrolls parent vertical and horizontal ScrollViews so the active cursor/selection focus stays comfortably visible.
     */
    fun scrollCursorIntoView(verticalScroll: ScrollView, horizontalScroll: HorizontalScrollView) {
        val textLayout = layout ?: return
        val content = text ?: return
        val offset = getActiveOffset(content.length)
        val line = textLayout.getLineForOffset(offset)
        val lineTop = textLayout.getLineTop(line) + paddingTop
        val lineBottom = textLayout.getLineBottom(line) + paddingTop
        val marginY = (40 * resources.displayMetrics.density).toInt()

        val visibleTop = verticalScroll.scrollY
        val visibleBottom = visibleTop + verticalScroll.height
        if (verticalScroll.height > 0) {
            when {
                lineTop - marginY < visibleTop -> {
                    verticalScroll.smoothScrollTo(0, (lineTop - marginY).coerceAtLeast(0))
                }
                lineBottom + marginY > visibleBottom -> {
                    verticalScroll.smoothScrollTo(0, (lineBottom + marginY - verticalScroll.height).coerceAtLeast(0))
                }
            }
        }

        if (horizontalScroll.width > 0) {
            val cursorX = (textLayout.getPrimaryHorizontal(offset) + paddingLeft).toInt()
            val marginX = (48 * resources.displayMetrics.density).toInt()
            val visibleLeft = horizontalScroll.scrollX
            val visibleRight = visibleLeft + horizontalScroll.width
            when {
                cursorX - marginX < visibleLeft -> {
                    horizontalScroll.smoothScrollTo((cursorX - marginX).coerceAtLeast(0), 0)
                }
                cursorX + marginX > visibleRight -> {
                    horizontalScroll.smoothScrollTo((cursorX + marginX - horizontalScroll.width).coerceAtLeast(0), 0)
                }
            }
        }
    }
}
