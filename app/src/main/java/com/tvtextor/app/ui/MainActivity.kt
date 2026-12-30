package com.tvtextor.app.ui

import android.Manifest
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.tvtextor.app.R
import com.tvtextor.app.core.CharsetDetector
import com.tvtextor.app.core.ClipboardHelper
import com.tvtextor.app.core.DocumentManager
import com.tvtextor.app.core.EditorSession
import com.tvtextor.app.core.EditorSettings
import com.tvtextor.app.core.SettingsRepository
import com.tvtextor.app.core.TextStatsCalculator
import com.tvtextor.app.core.UndoRedoManager
import com.tvtextor.app.databinding.ActivityMainBinding
import java.io.File
import java.nio.charset.Charset
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var documentManager: DocumentManager
    private lateinit var clipboardHelper: ClipboardHelper
    private val undoRedo = UndoRedoManager(maxOperations = 100, maxTotalChars = 512_000)

    private var appliedSettings: EditorSettings = EditorSettings()
    private var currentUri: Uri? = null
    private var currentDocName: String = "Без названия.txt"
    private var currentCharset: Charset = Charsets.UTF_8
    private var isModified: Boolean = false

    private var suppressTextWatcher: Boolean = false
    private var pendingBeforeText: String = ""
    private var pendingEditStart: Int = 0
    private var pendingCursorBefore: Int = 0

    private var pendingActionAfterSave: (() -> Unit)? = null
    private var pendingStorageAction: (() -> Unit)? = null

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        val action = pendingStorageAction
        pendingStorageAction = null
        action?.invoke()
    }

    private var lastHasSel: Boolean? = null
    private var lastHasClip: Boolean? = null
    private var lastHasText: Boolean? = null
    private var lastCanUndo: Boolean? = null
    private var lastCanRedo: Boolean? = null
    private var ignoreHeldDpadKeyCode: Int = -1

    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        runOnUiThread { updateToolbarStates() }
    }

    // SAF Open Document launcher
    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            documentManager.takePersistablePermission(uri, writeAccess = true)
            loadDocumentFromUri(uri)
        }
    }

    // SAF Create Document (Save As) launcher
    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null) {
            documentManager.takePersistablePermission(uri, writeAccess = true)
            saveDocumentToUri(uri, documentManager.resolveDisplayName(uri))
        } else {
            pendingActionAfterSave = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        settingsRepo = SettingsRepository(this)
        appliedSettings = settingsRepo.load()
        setTheme(if (appliedSettings.darkTheme) R.style.Theme_TVTextor_Dark else R.style.Theme_TVTextor_Light)

        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        documentManager = DocumentManager(this)
        clipboardHelper = ClipboardHelper(this)
        // Warm up InputMethodManager early so first OK press opens keyboard faster
        getSystemService(INPUT_METHOD_SERVICE)
        currentDocName = getString(R.string.default_doc_name)

        setupEditor()
        setupToolbar()
        setupSelectionBanner()
        setupBackHandler()
        applySettings(appliedSettings)

        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "1.0.0"
        binding.tvRemoteHint.text = getString(R.string.status_version, versionName)

        // Restore session if returning from theme change recreation
        if (EditorSession.shouldRestoreToEditor && EditorSession.hasActiveSession) {
            EditorSession.shouldRestoreToEditor = false
            restoreFromSession()
        } else if (savedInstanceState == null) {
            val handledIntent = handleIncomingFileIntent(intent)
            if (!handledIntent) {
                updateHeader()
                updateStatsAndCursor()
                updateToolbarStates()
            }
        } else {
            // Standard config change / process recreation
            if (EditorSession.hasActiveSession) {
                restoreFromSession()
            } else {
                updateHeader()
                updateStatsAndCursor()
                updateToolbarStates()
            }
        }

        // Start with clear focus on the editor so user can immediately type or press OK for IME
        binding.editorEditText.post {
            if (!binding.toolbarRow.hasFocus()) {
                binding.editorEditText.requestFocus()
            }
            updateEditorBorderAndHint()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_EDIT) {
            val uri = intent.data ?: return
            confirmDiscardIfModified {
                loadDocumentFromUri(uri)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        clipboardHelper.addListener(clipboardListener)

        val latestSettings = settingsRepo.load()
        if (latestSettings.darkTheme != appliedSettings.darkTheme) {
            saveToSession(forThemeRecreate = true)
            recreate()
            return
        }
        if (latestSettings != appliedSettings) {
            appliedSettings = latestSettings
            applySettings(latestSettings)
        }
        updateToolbarStates()
    }

    override fun onPause() {
        clipboardHelper.removeListener(clipboardListener)
        saveToSession(forThemeRecreate = false)
        super.onPause()
    }

    /**
     * Moves focus to a toolbar or banner button even when Android is in touch mode
     * (after the user clicked or selected text with an Air Mouse).
     * Leaves focusableInTouchMode=false afterwards so mouse clicks still work in a single tap.
     */
    private fun focusButtonReliably(target: View) {
        if (target.isInTouchMode && !target.isFocusableInTouchMode) {
            target.isFocusableInTouchMode = true
            target.requestFocus()
            target.isFocusableInTouchMode = false
        } else {
            target.requestFocus()
        }
    }

    private fun isSoftKeyboardVisible(): Boolean {
        val insets = ViewCompat.getRootWindowInsets(binding.root) ?: return false
        return insets.isVisible(WindowInsetsCompat.Type.ime())
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ignoreHeldDpadKeyCode != -1 && event.keyCode == ignoreHeldDpadKeyCode) {
            if (event.action == KeyEvent.ACTION_UP) {
                ignoreHeldDpadKeyCode = -1
            }
            return true
        }
        // Intercept BACK before any lingering empty ActionMode (left over after cancelling
        // an Air Mouse selection) can swallow it. Let the system close the IME first if open.
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            binding.editorEditText.hasFocus() &&
            !isSoftKeyboardVisible()
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                return true
            }
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                if (binding.editorEditText.isSelectionMode) {
                    binding.editorEditText.stopSelectionMode(collapseSelection = true)
                } else {
                    binding.editorEditText.finishActiveActionMode()
                    binding.editorEditText.hideSystemKeyboard()
                    focusButtonReliably(binding.btnNew)
                    updateEditorBorderAndHint()
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // Android 10+ restricts clipboard reads when unfocused; refresh now
            updateToolbarStates()
        }
    }

    private fun saveToSession(forThemeRecreate: Boolean) {
        EditorSession.save(
            text = binding.editorEditText.text?.toString() ?: "",
            uri = currentUri,
            name = currentDocName,
            charset = currentCharset,
            isModified = isModified,
            selStart = binding.editorEditText.selectionStart.coerceAtLeast(0),
            selEnd = binding.editorEditText.selectionEnd.coerceAtLeast(0)
        )
        if (forThemeRecreate) {
            EditorSession.shouldRestoreToEditor = true
        }
    }

    private fun restoreFromSession() {
        suppressTextWatcher = true
        binding.editorEditText.setText(EditorSession.text)
        val len = EditorSession.text.length
        val s = EditorSession.selStart.coerceIn(0, len)
        val e = EditorSession.selEnd.coerceIn(0, len)
        binding.editorEditText.setSelection(s, e)
        suppressTextWatcher = false

        currentUri = EditorSession.documentUri
        currentDocName = EditorSession.documentName
        currentCharset = EditorSession.charset
        isModified = EditorSession.isModified
        undoRedo.clear(markAsSaved = !isModified)

        updateHeader()
        updateStatsAndCursor()
        updateToolbarStates()
    }

    private fun handleIncomingFileIntent(incomingIntent: Intent?): Boolean {
        if (incomingIntent == null) return false
        val action = incomingIntent.action
        val uri = incomingIntent.data
        if ((action == Intent.ACTION_VIEW || action == Intent.ACTION_EDIT) && uri != null) {
            loadDocumentFromUri(uri)
            return true
        }
        return false
    }

    private fun setupEditor() {
        val editor = binding.editorEditText

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (suppressTextWatcher) return
                pendingEditStart = start
                pendingBeforeText = s?.subSequence(start, (start + count).coerceAtMost(s.length))?.toString() ?: ""
                pendingCursorBefore = editor.selectionEnd.coerceAtLeast(0)
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (suppressTextWatcher || s == null) return
                val afterText = s.subSequence(start, (start + count).coerceAtMost(s.length)).toString()
                if (pendingBeforeText != afterText) {
                    undoRedo.recordEdit(
                        start = pendingEditStart,
                        before = pendingBeforeText,
                        after = afterText,
                        cursorBefore = pendingCursorBefore,
                        cursorAfter = start + count
                    )
                    if (!isModified) {
                        isModified = true
                        updateHeader()
                    }
                }
            }

            override fun afterTextChanged(s: Editable?) {
                if (suppressTextWatcher) return
                isModified = undoRedo.isModified || (currentUri == null && !s.isNullOrEmpty())
                updateHeader()
                updateStatsAndCursor()
                updateToolbarStates()
                scrollEditorCursorIntoView()
            }
        })

        editor.onSelectionModeChanged = { active ->
            updateSelectionModeUi(active)
            updateEditorBorderAndHint()
            updateToolbarStates()
            if (active) {
                scrollEditorCursorIntoView()
            }
        }

        editor.onCursorOrSelectionChanged = { _, _ ->
            updateStatsAndCursor()
            updateToolbarStates()
            scrollEditorCursorIntoView()
        }

        editor.onOpenContextMenuRequested = {
            showEditorContextMenu()
        }

        editor.onFocusSelectionBannerRequested = {
            if (binding.selectionBanner.visibility == View.VISIBLE) {
                ignoreHeldDpadKeyCode = KeyEvent.KEYCODE_DPAD_RIGHT
                focusButtonReliably(binding.btnBannerSwapEdge)
            }
        }

        editor.onFocusToolbarCopyRequested = {
            ignoreHeldDpadKeyCode = KeyEvent.KEYCODE_DPAD_LEFT
            if (binding.btnCopy.isEnabled) {
                focusButtonReliably(binding.btnCopy)
            } else {
                focusButtonReliably(binding.btnSelectMode)
            }
        }

        editor.onExitEditorToToolbar = {
            editor.finishActiveActionMode()
            editor.hideSystemKeyboard()
            focusButtonReliably(binding.btnNew)
            updateEditorBorderAndHint()
        }

        editor.onShortcutUndo = { performUndo() }
        editor.onShortcutRedo = { performRedo() }
        editor.onShortcutSave = { performSave() }
        editor.onShortcutOpen = { performOpenFile() }
        editor.onShortcutNew = { performNewDocument() }
        editor.onShortcutCopy = { performCopy() }
        editor.onShortcutCut = { performCut() }
        editor.onShortcutPaste = { performPaste() }

        editor.setOnFocusChangeListener { _, _ ->
            updateEditorBorderAndHint()
        }

        // Recompute editor width when viewport resizes (supports Word Wrap ON/OFF cleanly)
        binding.editorHorizontalScroll.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if ((right - left) != (oldRight - oldLeft)) {
                updateEditorWrapLayout()
            }
        }
    }

    private fun setupToolbar() {
        binding.btnNew.setOnClickListener { performNewDocument() }
        binding.btnOpen.setOnClickListener { performOpenFile() }
        binding.btnSave.setOnClickListener { performSave() }
        binding.btnSaveAs.setOnClickListener { performSaveAs() }
        binding.btnSelectMode.setOnClickListener { toggleSelectionModeFromToolbar() }
        binding.btnCopy.setOnClickListener { performCopy(returnFocusToEditor = false) }
        binding.btnCut.setOnClickListener { performCut(returnFocusToEditor = false) }
        binding.btnPaste.setOnClickListener { performPaste(returnFocusToEditor = true) }
        binding.btnSelectAll.setOnClickListener {
            binding.editorEditText.requestFocus()
            binding.editorEditText.selectAllText()
        }
        binding.btnUndo.setOnClickListener { performUndo() }
        binding.btnRedo.setOnClickListener { performRedo() }
        binding.btnSettings.setOnClickListener {
            saveToSession(forThemeRecreate = false)
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnHelp.setOnClickListener {
            showHelpDialog()
        }
        // Always move from top-right icons (Settings / Help) down to the rightmost enabled
        // toolbar button (nextFocusDown alone fails when btnRedo is disabled).
        val topBarIconKeyListener = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                val candidates = listOf(
                    binding.btnRedo, binding.btnUndo, binding.btnPaste, binding.btnCut,
                    binding.btnCopy, binding.btnSelectAll, binding.btnSelectMode,
                    binding.btnSaveAs, binding.btnSave, binding.btnOpen, binding.btnNew
                )
                val target = candidates.firstOrNull { it.isEnabled && it.visibility == View.VISIBLE }
                    ?: binding.btnSelectMode
                focusButtonReliably(target)
                return@OnKeyListener true
            }
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_MENU) {
                showEditorContextMenu()
                return@OnKeyListener true
            }
            false
        }
        binding.btnSettings.setOnKeyListener(topBarIconKeyListener)
        binding.btnHelp.setOnKeyListener(topBarIconKeyListener)

        // Update bottom hint when any toolbar button receives focus
        val toolbarButtons = listOf(
            binding.btnNew, binding.btnOpen, binding.btnSave, binding.btnSaveAs,
            binding.btnSelectMode, binding.btnCopy, binding.btnCut, binding.btnPaste,
            binding.btnSelectAll, binding.btnUndo, binding.btnRedo
        )
        for (btn in toolbarButtons) {
            btn.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    updateEditorBorderAndHint()
                }
            }
            btn.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_MENU) {
                    showEditorContextMenu()
                    return@setOnKeyListener true
                }
                false
            }
        }
    }

    private fun setupSelectionBanner() {
        binding.btnBannerSwapEdge.setOnClickListener {
            swapSelectionEdge()
            binding.editorEditText.requestFocus()
        }
        binding.btnBannerCopy.setOnClickListener {
            performCopy(returnFocusToEditor = true)
        }
        binding.btnBannerCut.setOnClickListener {
            performCut(returnFocusToEditor = true)
        }
    }

    private fun swapSelectionEdge() {
        val editor = binding.editorEditText
        editor.swapSelectionAnchor()
        val msg = if (editor.isMovingLeftEdge()) {
            getString(R.string.toast_edge_swapped_left)
        } else {
            getString(R.string.toast_edge_swapped_right)
        }
        showToast(msg)
        updateStatsAndCursor()
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.editorEditText.isSelectionMode) {
                    binding.editorEditText.stopSelectionMode(collapseSelection = true)
                    return
                }
                if (binding.editorEditText.hasFocus()) {
                    binding.editorEditText.finishActiveActionMode()
                    binding.editorEditText.hideSystemKeyboard()
                    focusButtonReliably(binding.btnNew)
                    updateEditorBorderAndHint()
                    return
                }
                confirmDiscardIfModified {
                    EditorSession.clear()
                    finish()
                }
            }
        })
    }

    private fun applySettings(settings: EditorSettings) {
        val editor = binding.editorEditText
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.fontSizeSp.toFloat())
        editor.typeface = if (settings.useMonospace) Typeface.MONOSPACE else Typeface.SANS_SERIF

        // Apply editor width percentage centered on screen
        binding.editorOuterContainer.post {
            val totalW = binding.editorOuterContainer.width
            if (totalW > 0) {
                val lp = binding.editorCard.layoutParams as FrameLayout.LayoutParams
                lp.width = if (settings.editorWidthPercent >= 100) {
                    ViewGroup.LayoutParams.MATCH_PARENT
                } else {
                    (totalW * settings.editorWidthPercent / 100f).toInt()
                }
                binding.editorCard.layoutParams = lp
                updateEditorWrapLayout()
            }
        }
        updateEditorWrapLayout()
    }

    private fun updateEditorWrapLayout() {
        val editor = binding.editorEditText
        val scroll = binding.editorHorizontalScroll
        scroll.post {
            val viewportWidth = (scroll.width - scroll.paddingLeft - scroll.paddingRight).coerceAtLeast(200)
            val lp = editor.layoutParams
            if (appliedSettings.wordWrap) {
                lp.width = viewportWidth
                editor.layoutParams = lp
                editor.minWidth = viewportWidth
                editor.maxWidth = viewportWidth
                editor.setHorizontallyScrolling(false)
            } else {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                editor.layoutParams = lp
                editor.minWidth = viewportWidth
                editor.maxWidth = Int.MAX_VALUE
                editor.setHorizontallyScrolling(true)
            }
            editor.requestLayout()
        }
    }

    private fun updateHeader() {
        binding.tvDocumentName.text = currentDocName
    }

    private fun updateStatsAndCursor() {
        val text = binding.editorEditText.text ?: ""
        val selStart = binding.editorEditText.selectionStart.coerceAtLeast(0)
        val selEnd = binding.editorEditText.selectionEnd.coerceAtLeast(0)
        val stats = TextStatsCalculator.calculate(text, selStart, selEnd)

        binding.tvStats.text = getString(
            R.string.status_counts,
            stats.charCount,
            stats.wordCount,
            stats.lineCount
        )

        if (stats.selectedCount > 0) {
            binding.tvSelectedStatus.text = getString(R.string.status_selected, stats.selectedCount)
            binding.tvSelectedStatus.visibility = View.VISIBLE
        } else {
            binding.tvSelectedStatus.visibility = View.GONE
        }

        if (binding.editorEditText.isSelectionMode) {
            val base = getString(R.string.selection_banner_count, stats.selectedCount)
            binding.tvSelectionCount.text = if (stats.selectedCount > 0) {
                val edgeLabel = if (binding.editorEditText.isMovingLeftEdge()) {
                    getString(R.string.selection_edge_left)
                } else {
                    getString(R.string.selection_edge_right)
                }
                "$base  •  $edgeLabel"
            } else {
                base
            }
        }
    }

    private fun updateSelectionModeUi(active: Boolean) {
        binding.selectionBanner.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            val count = abs(binding.editorEditText.selectionEnd - binding.editorEditText.selectionStart)
            binding.tvSelectionCount.text = getString(R.string.selection_banner_count, count)
            binding.btnSelectMode.setBackgroundResource(R.drawable.bg_tv_button_active)
            binding.labelSelectMode.text = getString(R.string.action_select_mode_active)
            val amber = resolveThemeColor(R.attr.tvSelectModeAccent)
            binding.labelSelectMode.setTextColor(amber)
            binding.iconSelectMode.setColorFilter(amber)
        } else {
            binding.btnSelectMode.setBackgroundResource(R.drawable.bg_tv_button)
            binding.labelSelectMode.text = getString(R.string.action_select_mode)
            val primary = resolveThemeColor(R.attr.tvTextPrimary)
            binding.labelSelectMode.setTextColor(primary)
            binding.iconSelectMode.setColorFilter(primary)
        }
    }

    private fun updateEditorBorderAndHint() {
        val editor = binding.editorEditText
        when {
            editor.isSelectionMode -> {
                binding.editorCard.setBackgroundResource(R.drawable.bg_editor_select_mode)
            }
            editor.hasFocus() -> {
                binding.editorCard.setBackgroundResource(R.drawable.bg_editor_focused)
            }
            else -> {
                binding.editorCard.setBackgroundResource(R.drawable.bg_editor_normal)
            }
        }
    }

    private fun updateToolbarStates() {
        val hasSel = binding.editorEditText.hasTextSelection()
        val hasClip = clipboardHelper.hasText()
        val hasText = !binding.editorEditText.text.isNullOrEmpty()
        val canUndo = undoRedo.canUndo
        val canRedo = undoRedo.canRedo

        if (hasSel != lastHasSel) {
            lastHasSel = hasSel
            setButtonEnabled(binding.btnCopy, hasSel)
            setButtonEnabled(binding.btnCut, hasSel)
        }
        if (hasClip != lastHasClip) {
            lastHasClip = hasClip
            setButtonEnabled(binding.btnPaste, hasClip)
        }
        if (hasText != lastHasText) {
            lastHasText = hasText
            setButtonEnabled(binding.btnSelectAll, hasText)
        }
        if (canUndo != lastCanUndo) {
            lastCanUndo = canUndo
            setButtonEnabled(binding.btnUndo, canUndo)
        }
        if (canRedo != lastCanRedo) {
            lastCanRedo = canRedo
            setButtonEnabled(binding.btnRedo, canRedo)
        }
    }

    private fun setButtonEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1.0f else 0.40f
    }

    private fun scrollEditorCursorIntoView() {
        binding.editorEditText.post {
            binding.editorEditText.scrollCursorIntoView(
                binding.editorVerticalScroll,
                binding.editorHorizontalScroll
            )
        }
    }

    // region Actions

    private fun toggleSelectionModeFromToolbar() {
        val editor = binding.editorEditText
        if (editor.isSelectionMode) {
            editor.stopSelectionMode(collapseSelection = false)
            editor.requestFocus()
        } else {
            editor.requestFocus()
            editor.startSelectionMode()
            showToast(getString(R.string.toast_selection_started))
        }
    }

    private fun performNewDocument() {
        confirmDiscardIfModified {
            suppressTextWatcher = true
            binding.editorEditText.setText("")
            binding.editorEditText.setSelection(0)
            binding.editorEditText.stopSelectionMode(collapseSelection = false)
            suppressTextWatcher = false

            currentUri = null
            currentDocName = getString(R.string.default_doc_name)
            currentCharset = Charsets.UTF_8
            isModified = false
            undoRedo.clear(markAsSaved = true)

            updateHeader()
            updateStatsAndCursor()
            updateToolbarStates()
            binding.editorEditText.requestFocus()
            showToast(getString(R.string.toast_new_doc))
        }
    }

    private fun isRealFilePickerAvailable(probeIntent: Intent): Boolean {
        val resolved = packageManager.resolveActivity(probeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            ?: return false
        val pkg = resolved.activityInfo?.packageName?.lowercase() ?: return false
        val cls = resolved.activityInfo?.name?.lowercase() ?: return false
        // Android TV ships frameworkpackagestubs that catch SAF intents and show
        // "Action not supported in any app" instead of throwing ActivityNotFoundException.
        if (pkg.contains("stub") || cls.contains("stub")) {
            return false
        }
        return true
    }

    private fun runWithDownloadPermissionIfNeeded(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingStorageAction = action
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        action()
    }

    private fun performOpenFile() {
        confirmDiscardIfModified {
            runWithDownloadPermissionIfNeeded { showFallbackOpenDialog() }
        }
    }

    private fun performSave() {
        val uri = currentUri
        if (uri == null) {
            performSaveAs()
            return
        }
        saveDocumentToUri(uri, currentDocName)
    }

    private fun performSaveAs() {
        val suggested = if (currentDocName.isNotBlank()) currentDocName else getString(R.string.default_doc_name)
        runWithDownloadPermissionIfNeeded { showFallbackSaveDialog(suggested) }
    }

    private fun performCopy(returnFocusToEditor: Boolean = true) {
        val selected = binding.editorEditText.getSelectedText()
        if (selected.isEmpty()) {
            showToast(getString(R.string.toast_no_selection))
            return
        }
        val copied = clipboardHelper.copyText(selected)
        if (copied) {
            // Focus Paste before disabling Copy so Android does not jump focus up to Settings gear
            if (!returnFocusToEditor) {
                focusButtonReliably(binding.btnPaste)
            }
            // Clear selection immediately so the user can move and paste cleanly
            binding.editorEditText.clearTextSelection()
            binding.editorEditText.finishActiveActionMode()
            showToast(getString(R.string.toast_copied))
            updateToolbarStates()
        }
        if (returnFocusToEditor) {
            binding.editorEditText.requestFocus()
        } else if (copied && binding.btnPaste.isEnabled) {
            focusButtonReliably(binding.btnPaste)
        }
    }

    private fun performCut(returnFocusToEditor: Boolean = true) {
        val selected = binding.editorEditText.getSelectedText()
        if (selected.isEmpty()) {
            showToast(getString(R.string.toast_no_selection))
            return
        }
        if (clipboardHelper.copyText(selected)) {
            undoRedo.breakCoalesce()
            binding.editorEditText.deleteSelection()
            undoRedo.breakCoalesce()
            showToast(getString(R.string.toast_cut))
            updateToolbarStates()
        }
        if (returnFocusToEditor) {
            binding.editorEditText.requestFocus()
        }
    }

    private fun performPaste(returnFocusToEditor: Boolean = true) {
        val clipText = clipboardHelper.getText()
        if (clipText.isNullOrEmpty()) {
            showToast(getString(R.string.toast_clipboard_empty))
            return
        }
        undoRedo.breakCoalesce()
        binding.editorEditText.replaceSelectionWith(clipText)
        undoRedo.breakCoalesce()
        showToast(getString(R.string.toast_pasted))
        updateToolbarStates()
        if (returnFocusToEditor) {
            binding.editorEditText.requestFocus()
        }
    }

    private fun performUndo() {
        val edit = undoRedo.undo() ?: return
        applyUndoRedoChange(
            start = edit.start,
            deleteLength = edit.after.length,
            insertText = edit.before,
            targetCursor = edit.cursorBefore
        )
    }

    private fun performRedo() {
        val edit = undoRedo.redo() ?: return
        applyUndoRedoChange(
            start = edit.start,
            deleteLength = edit.before.length,
            insertText = edit.after,
            targetCursor = edit.cursorAfter
        )
    }

    private fun applyUndoRedoChange(start: Int, deleteLength: Int, insertText: String, targetCursor: Int) {
        val editable = binding.editorEditText.editableText ?: return
        suppressTextWatcher = true
        val safeStart = start.coerceIn(0, editable.length)
        val safeEnd = (safeStart + deleteLength).coerceIn(safeStart, editable.length)
        editable.replace(safeStart, safeEnd, insertText)
        val safeCursor = targetCursor.coerceIn(0, editable.length)
        binding.editorEditText.setSelection(safeCursor)
        binding.editorEditText.stopSelectionMode(collapseSelection = false)
        suppressTextWatcher = false

        isModified = undoRedo.isModified
        updateHeader()
        updateStatsAndCursor()
        updateToolbarStates()
        scrollEditorCursorIntoView()
    }

    // endregion

    // region File IO & Encoding

    private fun loadDocumentFromUri(uri: Uri) {
        val result = documentManager.readBytes(uri)
        result.onSuccess { readResult ->
            val detection = CharsetDetector.detectAndDecode(readResult.bytes)
            if (detection.isConfident) {
                applyLoadedDocument(uri, readResult.displayName, detection.text, detection.charset)
            } else {
                showEncodingPickerDialog(uri, readResult.displayName, readResult.bytes, detection.options)
            }
        }.onFailure { err ->
            showToast(getString(R.string.toast_open_error, err.localizedMessage ?: "неизвестная ошибка"))
        }
    }

    private fun applyLoadedDocument(uri: Uri, displayName: String, content: String, charset: Charset) {
        suppressTextWatcher = true
        binding.editorEditText.setText(content)
        binding.editorEditText.setSelection(0)
        binding.editorEditText.stopSelectionMode(collapseSelection = false)
        suppressTextWatcher = false

        currentUri = uri
        currentDocName = displayName
        currentCharset = charset
        isModified = false
        undoRedo.clear(markAsSaved = true)

        updateHeader()
        updateStatsAndCursor()
        updateToolbarStates()
        binding.editorVerticalScroll.scrollTo(0, 0)
        binding.editorHorizontalScroll.scrollTo(0, 0)
        binding.editorEditText.requestFocus()
        showToast(getString(R.string.toast_opened, displayName))
    }

    private fun saveDocumentToUri(uri: Uri, displayName: String) {
        val text = binding.editorEditText.text?.toString() ?: ""
        val result = documentManager.writeText(uri, text, currentCharset)
        result.onSuccess {
            currentUri = uri
            currentDocName = displayName
            isModified = false
            undoRedo.markSaved()
            updateHeader()
            updateToolbarStates()
            showToast(getString(R.string.toast_saved, displayName))

            val next = pendingActionAfterSave
            pendingActionAfterSave = null
            next?.invoke()
        }.onFailure { err ->
            pendingActionAfterSave = null
            showToast(getString(R.string.toast_save_error, err.localizedMessage ?: "ошибка записи"))
        }
    }

    // endregion

    // region Dialogs

    fun showEditorContextMenu() {
        val editor = binding.editorEditText
        val hasSelection = editor.hasTextSelection()
        val hasClip = clipboardHelper.hasText()
        val hasText = !editor.text.isNullOrEmpty()
        val items = mutableListOf<TvMenuItem>()

        if (hasSelection) {
            items.add(TvMenuItem("copy", getString(R.string.ctx_copy), R.drawable.ic_copy, "Ctrl+C") { performCopy() })
            items.add(TvMenuItem("cut", getString(R.string.ctx_cut), R.drawable.ic_cut, "Ctrl+X") { performCut() })
        }
        if (hasClip) {
            items.add(TvMenuItem("paste", getString(R.string.ctx_paste), R.drawable.ic_paste, "Ctrl+V") { performPaste() })
        }
        if (hasSelection) {
            items.add(TvMenuItem("delete", getString(R.string.ctx_delete), R.drawable.ic_cut) {
                undoRedo.breakCoalesce()
                editor.deleteSelection()
                undoRedo.breakCoalesce()
                editor.requestFocus()
            })
        }

        if (editor.isSelectionMode) {
            if (hasSelection) {
                items.add(TvMenuItem("swap_edge", getString(R.string.ctx_swap_edge), R.drawable.ic_select_mode, "Tab") {
                    swapSelectionEdge()
                    editor.requestFocus()
                })
            }
            items.add(TvMenuItem("stop_sel", getString(R.string.ctx_stop_selection), R.drawable.ic_select_mode) {
                editor.stopSelectionMode(collapseSelection = false)
                editor.requestFocus()
            })
        } else {
            items.add(TvMenuItem("start_sel", getString(R.string.ctx_start_selection), R.drawable.ic_select_mode) {
                editor.requestFocus()
                editor.startSelectionMode()
                showToast(getString(R.string.toast_selection_started))
            })
        }

        if (hasText) {
            items.add(TvMenuItem("sel_word", getString(R.string.ctx_select_word), R.drawable.ic_select_mode) {
                editor.requestFocus()
                editor.selectCurrentWord()
            })
            items.add(TvMenuItem("sel_line", getString(R.string.ctx_select_line), R.drawable.ic_select_mode) {
                editor.requestFocus()
                editor.selectCurrentLine()
            })
            items.add(TvMenuItem("sel_all", getString(R.string.ctx_select_all), R.drawable.ic_select_all, "Ctrl+A") {
                editor.requestFocus()
                editor.selectAllText()
            })
        }

        if (hasSelection) {
            items.add(TvMenuItem("clear_sel", getString(R.string.ctx_clear_selection), R.drawable.ic_back) {
                editor.clearTextSelection()
                editor.requestFocus()
                showToast(getString(R.string.toast_selection_cleared))
            })
        }

        if (undoRedo.canUndo) {
            items.add(TvMenuItem("undo", getString(R.string.ctx_undo), R.drawable.ic_undo, "Ctrl+Z") { performUndo() })
        }
        if (undoRedo.canRedo) {
            items.add(TvMenuItem("redo", getString(R.string.ctx_redo), R.drawable.ic_redo, "Ctrl+Y") { performRedo() })
        }

        items.add(TvMenuItem("to_toolbar", getString(R.string.ctx_to_toolbar), R.drawable.ic_back, "BACK") {
            editor.finishActiveActionMode()
            editor.hideSystemKeyboard()
            focusButtonReliably(binding.btnNew)
            updateEditorBorderAndHint()
        })

        TvContextMenuDialog(
            context = this,
            title = getString(R.string.ctx_title),
            items = items,
            hasSelection = hasSelection
        ).show()
    }

    private fun confirmDiscardIfModified(proceedAction: () -> Unit) {
        if (!isModified) {
            proceedAction()
            return
        }

        val dialog = Dialog(this, R.style.TvDialogTheme)
        val root = LayoutInflater.from(this).inflate(R.layout.dialog_unsaved, null)
        root.findViewById<TextView>(R.id.tvUnsavedMessage).text =
            getString(R.string.unsaved_message, currentDocName)

        val btnSave = root.findViewById<TextView>(R.id.btnDialogSave)
        val btnDontSave = root.findViewById<TextView>(R.id.btnDialogDontSave)
        val btnCancel = root.findViewById<TextView>(R.id.btnDialogCancel)

        btnSave.setOnClickListener {
            dialog.dismiss()
            pendingActionAfterSave = proceedAction
            performSave()
        }
        btnDontSave.setOnClickListener {
            dialog.dismiss()
            proceedAction()
        }
        btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        dialog.setContentView(root)
        dialog.show()
        btnSave.post { btnSave.requestFocus() }
    }

    private fun showEncodingPickerDialog(
        uri: Uri,
        displayName: String,
        rawBytes: ByteArray,
        options: List<CharsetDetector.EncodingOption>
    ) {
        val dialog = Dialog(this, R.style.TvDialogTheme)
        val inflater = LayoutInflater.from(this)
        val root = inflater.inflate(R.layout.dialog_encoding, null)
        val container = root.findViewById<LinearLayout>(R.id.encodingOptionsContainer)
        var firstOption: View? = null

        for (opt in options) {
            val row = inflater.inflate(R.layout.item_encoding, container, false)
            row.findViewById<TextView>(R.id.tvEncodingName).text = opt.displayLabel
            row.findViewById<TextView>(R.id.tvEncodingPreview).text = opt.preview.ifBlank { "(пусто)" }
            row.setOnClickListener {
                dialog.dismiss()
                val cs = Charset.forName(opt.name)
                val decoded = CharsetDetector.decode(rawBytes, cs)
                applyLoadedDocument(uri, displayName, decoded, cs)
            }
            container.addView(row)
            if (firstOption == null) firstOption = row
        }

        root.findViewById<TextView>(R.id.btnEncodingCancel).setOnClickListener {
            dialog.dismiss()
        }

        dialog.setContentView(root)
        dialog.show()
        firstOption?.post { firstOption.requestFocus() }
    }

    private fun showFallbackOpenDialog() {
        val files = documentManager.listSavedFiles()
        val dialog = Dialog(this, R.style.TvDialogTheme)
        val inflater = LayoutInflater.from(this)
        val root = inflater.inflate(R.layout.dialog_encoding, null)
        root.findViewById<TextView>(R.id.btnEncodingCancel).setOnClickListener { dialog.dismiss() }
        val container = root.findViewById<LinearLayout>(R.id.encodingOptionsContainer)

        val titleView = (root as ViewGroup).getChildAt(0) as? TextView
        val descView = root.getChildAt(1) as? TextView
        titleView?.text = getString(R.string.fallback_open_title)

        if (files.isEmpty()) {
            descView?.text = getString(R.string.fallback_open_empty)
        } else {
            descView?.text = getString(R.string.fallback_note_no_saf)
            var first: View? = null
            for (f in files) {
                val row = inflater.inflate(R.layout.item_encoding, container, false)
                row.findViewById<TextView>(R.id.tvEncodingName).text = f.displayName
                row.findViewById<TextView>(R.id.tvEncodingPreview).text = "${f.sizeBytes} байт"
                row.setOnClickListener {
                    dialog.dismiss()
                    loadDocumentFromUri(f.uri)
                }
                container.addView(row)
                if (first == null) first = row
            }
            dialog.setContentView(root)
            dialog.show()
            first?.post { first.requestFocus() }
            return
        }

        dialog.setContentView(root)
        dialog.show()
    }

    private fun showFallbackSaveDialog(suggestedName: String) {
        val dialog = Dialog(this, R.style.TvDialogTheme)
        val root = LayoutInflater.from(this).inflate(R.layout.dialog_save_fallback, null)
        val etName = root.findViewById<EditText>(R.id.etFallbackFilename)
        val tvExt = root.findViewById<TextView>(R.id.tvFallbackExt)

        val hasTxtSuffix = suggestedName.endsWith(".txt", ignoreCase = true)
        val initialBaseName = if (hasTxtSuffix) {
            suggestedName.dropLast(4)
        } else {
            suggestedName
        }
        tvExt.visibility = if (hasTxtSuffix || !suggestedName.contains('.')) View.VISIBLE else View.GONE
        etName.setText(initialBaseName)
        etName.setSelection(etName.text.length)

        // Preserve exact cursor position when user presses OK on TV remote to reopen keyboard
        etName.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val selStart = etName.selectionStart.coerceAtLeast(0)
                    val selEnd = etName.selectionEnd.coerceAtLeast(0)
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                    imm?.showSoftInput(etName, 0)
                    etName.post {
                        val len = etName.text?.length ?: 0
                        etName.setSelection(selStart.coerceIn(0, len), selEnd.coerceIn(0, len))
                    }
                    return@setOnKeyListener true
                }
                if (event.action == KeyEvent.ACTION_UP) {
                    return@setOnKeyListener true
                }
            }
            false
        }

        root.findViewById<TextView>(R.id.btnFallbackSaveConfirm).setOnClickListener {
            var name = etName.text.toString().trim()
            if (name.isEmpty() || name.contains('/') || name.contains('\\')) {
                showToast(getString(R.string.toast_invalid_filename))
                return@setOnClickListener
            }
            if (tvExt.visibility == View.VISIBLE && !name.endsWith(".txt", ignoreCase = true) && !name.contains('.')) {
                name += ".txt"
            } else if (!name.contains('.')) {
                name += ".txt"
            }
            dialog.dismiss()
            val text = binding.editorEditText.text?.toString() ?: ""
            val result = documentManager.saveToDownloads(name, text, currentCharset)
            result.onSuccess { saveRes ->
                currentUri = saveRes.uri
                currentDocName = saveRes.displayName
                isModified = false
                undoRedo.markSaved()
                updateHeader()
                updateToolbarStates()
                val msg = if (saveRes.savedInDownloads) {
                    getString(R.string.toast_saved_in_downloads, saveRes.displayName)
                } else {
                    getString(R.string.toast_saved_in_app_folder, saveRes.displayName)
                }
                showToast(msg)

                val next = pendingActionAfterSave
                pendingActionAfterSave = null
                next?.invoke()
            }.onFailure { err ->
                pendingActionAfterSave = null
                showToast(getString(R.string.toast_save_error, err.localizedMessage ?: "ошибка записи"))
            }
        }
        root.findViewById<TextView>(R.id.btnFallbackSaveCancel).setOnClickListener {
            pendingActionAfterSave = null
            dialog.dismiss()
        }

        dialog.setContentView(root)
        dialog.show()
        etName.post { etName.requestFocus() }
    }

    // endregion

    private fun showHelpDialog() {
        val faq = listOf(
            "Как ввести текст?" to
                "Находясь в поле ввода, нажмите кнопку «ОК» на пульте — откроется системная клавиатура. Также можно вводить текст с подключённой USB/Bluetooth-клавиатуры.",
            "Как перемещаться между текстом, панелью и настройками?" to
                "Внутри текста стрелки двигают курсор. На первой строке кнопка «Вверх» (или кнопка «Назад») переводит на панель инструментов. Повторное нажатие «Вверх» с панели переходит к иконкам настроек и справки. С них кнопка «Вниз» возвращает на панель.",
            "Как добавлять и убирать строки?" to
                "На последней строке текста кнопка «Вниз» на пульте создаёт новую строку. Если ничего в ней не писать и нажать «Вверх», пустая строка автоматически удалится.",
            "Как выделить текст пультом?" to
                "Нажмите кнопку «Выделить» на панели (или удерживайте «ОК» в тексте и выберите «Начать выделение»). Затем двигайте стрелками — выделение будет расширяться. Чтобы выделить весь документ, нажмите «Выделить всё». В контекстном меню также есть выделение отдельного слова или строки.",
            "Как поменять направление (край) выделения?" to
                "В режиме выделения удерживайте кнопку «Вправо», чтобы перейти к синей панели сверху, и нажмите «⇄ Край» (также доступно в контекстном меню или клавишей Tab). После этого стрелки будут двигать противоположный край выделения.",
            "Как скопировать, вырезать и вставить текст?" to
                "Выделите фрагмент и нажмите «Копировать» или «Вырезать» на панели (в режиме выделения можно удерживать кнопку «Влево», чтобы сразу перейти к «Копировать»). После копирования выделение снимается, чтобы было удобно перейти в нужное место и нажать «Вставить». Буфер обмена работает и с другими приложениями Android.",
            "Как пользоваться контекстным меню?" to
                "В поле редактирования удерживайте кнопку «ОК» или нажмите «MENU» на пульте. Откроется меню со всеми доступными действиями: копировать, вырезать, вставить, выделить слово/строку/всё, сменить край, отменить или повторить.",
            "Как пользоваться аэромышью?" to
                "Кликните в любое место текста, чтобы поставить курсор (экранная клавиатура при этом не мешает). Выделяйте фрагменты перетаскиванием, а двойное нажатие выделяет слово. Аэромышь работает одновременно с пультом без переключения режимов.",
            "Как отменить или повторить изменения?" to
                "Используйте кнопки «Отмена» и «Повтор» справа на панели инструментов (или в контекстном меню). На физической клавиатуре работают Ctrl+Z и Ctrl+Y.",
            "Как создать, открыть и сохранить файл?" to
                "Используйте кнопки «Новый», «Открыть», «Сохранить» и «Сохранить как». Документы сохраняются напрямую в папку Download основной памяти устройства и открываются оттуда же. При закрытии изменённого файла приложение предложит сохранить его.",
            "Как изменить размер шрифта, тему или ширину текста?" to
                "Нажмите на иконку шестерёнки в правом верхнем углу. Там можно настроить размер (от 16 до 50 sp) и стиль шрифта, перенос длинных строк, тёмную/светлую тему и ширину поля редактирования. Все настройки сохраняются автоматически."
        )

        val dialog = Dialog(this, R.style.TvDialogTheme)
        val inflater = LayoutInflater.from(this)
        val root = inflater.inflate(R.layout.dialog_help, null)
        val container = root.findViewById<LinearLayout>(R.id.helpEntriesContainer)
        val btnClose = root.findViewById<TextView>(R.id.btnHelpClose)

        for ((question, answer) in faq) {
            val item = inflater.inflate(R.layout.item_help_entry, container, false)
            item.findViewById<TextView>(R.id.tvHelpQuestion).text = question
            item.findViewById<TextView>(R.id.tvHelpAnswer).text = answer
            container.addView(item)
        }

        val scrollView = root.findViewById<android.widget.ScrollView>(R.id.helpScrollView)
        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.setContentView(root)
        dialog.show()
        // Balanced TV width (~74%) and height (~86%) so the Close button is never clipped
        val dm = resources.displayMetrics
        val targetWidth = (dm.widthPixels * 0.74f).toInt()
        val targetHeight = (dm.heightPixels * 0.86f).toInt()
        dialog.window?.setLayout(targetWidth, targetHeight)
        // Focus the scrollable FAQ area immediately so the user can press DOWN to read right away
        scrollView.post { scrollView.requestFocus() }
    }

    private fun resolveThemeColor(attrRes: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(attrRes, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
