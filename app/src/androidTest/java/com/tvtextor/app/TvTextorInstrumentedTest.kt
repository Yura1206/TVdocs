package com.tvtextor.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tvtextor.app.core.CharsetDetector
import com.tvtextor.app.core.DocumentManager
import com.tvtextor.app.core.EditorSession
import com.tvtextor.app.core.EditorSettings
import com.tvtextor.app.core.SettingsRepository
import com.tvtextor.app.editor.TvEditText
import com.tvtextor.app.ui.MainActivity
import com.tvtextor.app.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.charset.Charset

@RunWith(AndroidJUnit4::class)
class TvTextorInstrumentedTest {

    private lateinit var context: Context
    private lateinit var clipboard: ClipboardManager

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        EditorSession.clear()
        SettingsRepository(context).save(EditorSettings())
    }

    @Test
    fun editor_russianAndEnglishText_updatesStatsAndUnsavedBadge() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                val stats = activity.findViewById<TextView>(R.id.tvStats)
                val unsaved = activity.findViewById<TextView>(R.id.tvUnsavedBadge)

                editor.setText("Привет мир\nHello TV")
                assertEquals(View.VISIBLE, unsaved.visibility)
                val statsText = stats.text.toString()
                assertTrue("Expected 4 words in '$statsText'", statsText.contains("Слов: 4"))
                assertTrue("Expected 2 lines in '$statsText'", statsText.contains("Строк: 2"))
            }
        }
    }

    @Test
    fun dpad_movesCursorAndDoesNotEscapeEditorFocus() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.requestFocus()
                editor.setText("Строка один\nСтрока два")
                editor.setSelection(0)

                // Move RIGHT twice
                dispatchKey(editor, KeyEvent.KEYCODE_DPAD_RIGHT)
                dispatchKey(editor, KeyEvent.KEYCODE_DPAD_RIGHT)
                assertEquals(2, editor.selectionEnd)
                assertTrue("Editor should keep focus", editor.hasFocus())

                // Move LEFT at start stays in editor
                editor.setSelection(0)
                dispatchKey(editor, KeyEvent.KEYCODE_DPAD_LEFT)
                assertEquals(0, editor.selectionEnd)
                assertTrue("Editor should keep focus at start", editor.hasFocus())
            }

            // Wait for layout pass then test UP/DOWN line movement
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.setSelection(3)
                dispatchKey(editor, KeyEvent.KEYCODE_DPAD_DOWN)
                assertTrue("Cursor should move to line 2", editor.selectionEnd >= 12)
                assertTrue("Editor must keep focus on DPAD_DOWN", editor.hasFocus())

                dispatchKey(editor, KeyEvent.KEYCODE_DPAD_UP)
                assertTrue("Cursor should move back to line 1", editor.selectionEnd < 12)
                assertTrue("Editor must keep focus on DPAD_UP", editor.hasFocus())
            }
        }
    }

    @Test
    fun dpadSelectionMode_expandsCopiesCutsAndPastes() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                val banner = activity.findViewById<View>(R.id.selectionBanner)
                val btnCopy = activity.findViewById<View>(R.id.btnCopy)
                val btnCut = activity.findViewById<View>(R.id.btnCut)
                val btnPaste = activity.findViewById<View>(R.id.btnPaste)

                editor.requestFocus()
                editor.setText("Привет Android TV")
                editor.setSelection(0)

                editor.startSelectionMode()
                assertTrue(editor.isSelectionMode)
                assertEquals(View.VISIBLE, banner.visibility)

                repeat(6) {
                    dispatchKey(editor, KeyEvent.KEYCODE_DPAD_RIGHT)
                }
                assertEquals("Привет", editor.getSelectedText())

                // Copy via toolbar button
                btnCopy.performClick()
                val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                assertEquals("Привет", clipText)

                // Cut via toolbar button
                btnCut.performClick()
                assertEquals(" Android TV", editor.text.toString())

                // Paste at end
                editor.setSelection(editor.text!!.length)
                btnPaste.performClick()
                assertEquals(" Android TVПривет", editor.text.toString())
            }
        }
    }

    @Test
    fun selectWordLineAndAll() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.setText("Первая строка\nВторая строка")
                editor.setSelection(2)
                assertTrue(editor.selectCurrentWord())
                assertEquals("Первая", editor.getSelectedText())

                editor.setSelection(18)
                assertTrue(editor.selectCurrentLine())
                assertEquals("Вторая строка", editor.getSelectedText())

                editor.selectAllText()
                assertEquals("Первая строка\nВторая строка", editor.getSelectedText())

                editor.clearTextSelection()
                assertFalse(editor.hasTextSelection())
                assertFalse(editor.isSelectionMode)
            }
        }
    }

    @Test
    fun dpadSelection_canExpandFromBothSides() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.requestFocus()
                editor.setText("один два три")
                editor.setSelection(5) // before "два"

                editor.startSelectionMode()
                // Expand right side over "два"
                repeat(3) { dispatchKey(editor, KeyEvent.KEYCODE_DPAD_RIGHT) }
                assertEquals("два", editor.getSelectedText())
                assertFalse(editor.isMovingLeftEdge())

                // Swap to left edge and expand left by 5 chars ("один ")
                editor.swapSelectionAnchor()
                assertTrue(editor.isMovingLeftEdge())
                repeat(5) { dispatchKey(editor, KeyEvent.KEYCODE_DPAD_LEFT) }
                assertEquals("один два", editor.getSelectedText())

                // Swap back to right edge and expand right by 4 chars (" три")
                editor.swapSelectionAnchor()
                assertFalse(editor.isMovingLeftEdge())
                repeat(4) { dispatchKey(editor, KeyEvent.KEYCODE_DPAD_RIGHT) }
                assertEquals("один два три", editor.getSelectedText())
            }
        }
    }

    @Test
    fun undoAndRedo_restoreTextCorrectly() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                val btnUndo = activity.findViewById<View>(R.id.btnUndo)
                val btnRedo = activity.findViewById<View>(R.id.btnRedo)

                editor.setText("Начало")
                editor.editableText!!.append(" конец")
                assertEquals("Начало конец", editor.text.toString())

                btnUndo.performClick()
                assertEquals("Начало", editor.text.toString())

                btnRedo.performClick()
                assertEquals("Начало конец", editor.text.toString())
            }
        }
    }

    @Test
    fun externalClipboardText_pastesIntoEditor() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                clipboard.setPrimaryClip(ClipData.newPlainText("External", "Текст из браузера"))
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                val btnPaste = activity.findViewById<View>(R.id.btnPaste)
                editor.setText("")
                btnPaste.performClick()
                assertEquals("Текст из браузера", editor.text.toString())
            }
        }
    }

    @Test
    fun airMousePointerEvents_exitRemoteSelectionModeAndAllowFocus() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.setText("Тест аэромыши на телевизоре")
                editor.startSelectionMode()
                assertTrue(editor.isSelectionMode)

                val now = SystemClock.uptimeMillis()
                val props = arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_MOUSE
                })
                val coords = arrayOf(MotionEvent.PointerCoords().apply {
                    x = 120f
                    y = 40f
                    pressure = 1f
                    size = 1f
                })
                val down = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, 1, props, coords,
                    0, MotionEvent.BUTTON_PRIMARY, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
                )
                val up = MotionEvent.obtain(
                    now, now + 40, MotionEvent.ACTION_UP, 1, props, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
                )
                editor.dispatchTouchEvent(down)
                editor.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()

                assertFalse("Mouse click should cleanly exit remote selection mode", editor.isSelectionMode)
            }
        }
    }

    @Test
    fun settings_persistAcrossReload() {
        val repo = SettingsRepository(context)
        repo.save(
            EditorSettings(
                fontSizeSp = 28,
                useMonospace = true,
                wordWrap = false,
                darkTheme = false,
                editorWidthPercent = 85
            )
        )

        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals("28 sp", activity.findViewById<TextView>(R.id.tvFontSizeValue).text.toString())
                assertEquals("Моноширинный", activity.findViewById<TextView>(R.id.tvFontFamilyValue).text.toString())
                assertEquals("Выключен", activity.findViewById<TextView>(R.id.tvWordWrapValue).text.toString())
                assertEquals("Светлая", activity.findViewById<TextView>(R.id.tvThemeValue).text.toString())
                assertEquals("Средняя (85%)", activity.findViewById<TextView>(R.id.tvEditorWidthValue).text.toString())
            }
        }
    }

    @Test
    fun airMouseDragSelection_selectsTextFragment() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.requestFocus()
                editor.setText("Выделение текста мышью на экране TV")
                editor.setSelection(0)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                val layout = editor.layout
                val startX = editor.paddingLeft + layout.getPrimaryHorizontal(0) + 2f
                val endX = editor.paddingLeft + layout.getPrimaryHorizontal(9)
                val y = editor.paddingTop + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f

                val downTime = SystemClock.uptimeMillis()
                val props = arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_MOUSE
                })
                fun makeEvent(action: Int, eventTime: Long, x: Float, buttonState: Int): MotionEvent {
                    val coords = arrayOf(MotionEvent.PointerCoords().apply {
                        this.x = x
                        this.y = y
                        pressure = 1f
                        size = 1f
                    })
                    return MotionEvent.obtain(
                        downTime, eventTime, action, 1, props, coords,
                        0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
                    )
                }

                val down = makeEvent(MotionEvent.ACTION_DOWN, downTime, startX, MotionEvent.BUTTON_PRIMARY)
                editor.dispatchTouchEvent(down)
                down.recycle()

                val steps = 8
                for (i in 1..steps) {
                    val mx = startX + (endX - startX) * (i.toFloat() / steps)
                    val move = makeEvent(MotionEvent.ACTION_MOVE, downTime + i * 25L, mx, MotionEvent.BUTTON_PRIMARY)
                    editor.dispatchTouchEvent(move)
                    move.recycle()
                }

                val up = makeEvent(MotionEvent.ACTION_UP, downTime + 250L, endX, 0)
                editor.dispatchTouchEvent(up)
                up.recycle()

                val selected = editor.getSelectedText()
                assertTrue("Expected mouse drag to select text, got '$selected'", selected.length >= 3)
            }
        }
    }

    @Test
    fun contextMenu_hidesPasteWhenClipboardEmpty_showsWhenPopulated() {
        // Clear clipboard
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("empty", ""))
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.setText("Текст для меню")
                editor.setSelection(0)
                activity.showEditorContextMenu()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            onView(withText("Вставить")).inRoot(isDialog()).check(doesNotExist())
            // Dismiss menu with BACK
            androidx.test.espresso.Espresso.pressBack()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            // Populate clipboard and reopen menu
            scenario.onActivity { activity ->
                clipboard.setPrimaryClip(ClipData.newPlainText("Test", "Из буфера"))
                activity.showEditorContextMenu()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            onView(withText("Вставить")).inRoot(isDialog()).check(matches(isDisplayed()))
            androidx.test.espresso.Espresso.pressBack()
        }
    }

    @Test
    fun unsavedChangesDialog_cancelKeepsText_dontSaveClears() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                editor.setText("Важная заметка")
                activity.findViewById<View>(R.id.btnNew).performClick()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            // Dialog buttons must be visible
            onView(withText("Сохранить")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Не сохранять")).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Отмена")).inRoot(isDialog()).check(matches(isDisplayed()))
            // Use direct view click action to avoid Android TV virtual-input window-focus race
            onView(withText("Отмена")).inRoot(isDialog()).perform(performDirectClick())
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            // Cancel preserves text
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                assertEquals("Важная заметка", editor.text.toString())
                activity.findViewById<View>(R.id.btnNew).performClick()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            // Don't Save clears document
            onView(withText("Не сохранять")).inRoot(isDialog()).perform(performDirectClick())
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                val editor = activity.findViewById<TvEditText>(R.id.editorEditText)
                assertEquals("", editor.text.toString())
            }
        }
    }

    @Test
    fun documentManager_saveReadUtf8AndDetectWin1251() {
        val docMgr = DocumentManager(context)
        val dir = docMgr.getFallbackDocumentsDir()
        val utf8File = File(dir, "test_utf8.txt")
        val saveAsFile = File(dir, "test_save_as.txt")
        val win1251File = File(dir, "test_win1251.txt")

        try {
            val sampleText = "Привет, Android TV!\nВторая строка на русском.\nEnglish line 123."
            assertTrue(docMgr.writeText(Uri.fromFile(utf8File), sampleText, Charsets.UTF_8).isSuccess)
            val readUtf8 = docMgr.readBytes(Uri.fromFile(utf8File)).getOrThrow()
            val detectedUtf8 = CharsetDetector.detectAndDecode(readUtf8.bytes)
            assertTrue(detectedUtf8.isConfident)
            assertEquals("UTF-8", detectedUtf8.displayName)
            assertEquals(sampleText, detectedUtf8.text)

            // Save As round-trip
            assertTrue(docMgr.writeText(Uri.fromFile(saveAsFile), "$sampleText\nSave As OK", Charsets.UTF_8).isSuccess)
            assertEquals("$sampleText\nSave As OK", saveAsFile.readText(Charsets.UTF_8))

            // Windows-1251 legacy file detection
            val legacyText = "Старый русский текстовый документ в кодировке Windows-1251."
            val win1251 = Charset.forName("windows-1251")
            win1251File.writeBytes(legacyText.toByteArray(win1251))
            val readLegacy = docMgr.readBytes(Uri.fromFile(win1251File)).getOrThrow()
            val detectedLegacy = CharsetDetector.detectAndDecode(readLegacy.bytes)
            assertFalse(detectedLegacy.isConfident)
            assertEquals("Win-1251", detectedLegacy.displayName)
            assertEquals(legacyText, detectedLegacy.text)
        } finally {
            utf8File.delete()
            saveAsFile.delete()
            win1251File.delete()
        }
    }

    private fun performDirectClick(): androidx.test.espresso.ViewAction {
        return object : androidx.test.espresso.ViewAction {
            override fun getConstraints() = isDisplayed()
            override fun getDescription() = "perform direct click on dialog button"
            override fun perform(uiController: androidx.test.espresso.UiController, view: View) {
                view.performClick()
            }
        }
    }

    private fun dispatchKey(target: View, keyCode: Int) {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val up = KeyEvent(KeyEvent.ACTION_UP, keyCode)
        target.dispatchKeyEvent(down)
        target.dispatchKeyEvent(up)
    }
}
