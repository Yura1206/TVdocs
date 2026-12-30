package com.tvtextor.app.ui

import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import com.tvtextor.app.R
import com.tvtextor.app.core.EditorSettings
import com.tvtextor.app.core.SettingsRepository
import com.tvtextor.app.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var settings: EditorSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        settingsRepo = SettingsRepository(this)
        settings = settingsRepo.load()
        setTheme(if (settings.darkTheme) R.style.Theme_TVTextor_Dark else R.style.Theme_TVTextor_Light)

        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupListeners()
        binding.previewHorizontalScroll.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if ((right - left) != (oldRight - oldLeft)) {
                updatePreviewWrapLayout()
            }
        }
        renderSettings()

        // Focus first setting row nicely for TV D-pad users
        binding.rowFontSize.post {
            binding.rowFontSize.requestFocus()
        }
    }

    private fun setupListeners() {
        binding.btnSettingsBack.setOnClickListener {
            finish()
        }

        binding.rowFontSize.setOnClickListener {
            stepFontSize(+1)
        }
        binding.btnFontMinus.setOnClickListener {
            stepFontSize(-1)
        }
        binding.btnFontPlus.setOnClickListener {
            stepFontSize(+1)
        }
        binding.rowFontSize.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        stepFontSize(-1)
                        return@setOnKeyListener true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        stepFontSize(+1)
                        return@setOnKeyListener true
                    }
                }
            }
            false
        }

        binding.rowFontFamily.setOnClickListener {
            toggleFontFamily()
        }
        binding.rowFontFamily.setOnKeyListener(leftRightToggleListener { toggleFontFamily() })

        binding.rowWordWrap.setOnClickListener {
            toggleWordWrap()
        }
        binding.rowWordWrap.setOnKeyListener(leftRightToggleListener { toggleWordWrap() })

        binding.rowTheme.setOnClickListener {
            toggleTheme()
        }
        binding.rowTheme.setOnKeyListener(leftRightToggleListener { toggleTheme() })

        binding.rowEditorWidth.setOnClickListener {
            stepEditorWidth(+1)
        }
        binding.rowEditorWidth.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        stepEditorWidth(-1)
                        return@setOnKeyListener true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        stepEditorWidth(+1)
                        return@setOnKeyListener true
                    }
                }
            }
            false
        }
    }

    private fun leftRightToggleListener(action: () -> Unit): View.OnKeyListener {
        return View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN &&
                (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
            ) {
                action()
                return@OnKeyListener true
            }
            false
        }
    }

    private fun stepFontSize(delta: Int) {
        val sizes = SettingsRepository.ALLOWED_FONT_SIZES
        val currentIdx = sizes.indexOf(settings.fontSizeSp).let { if (it >= 0) it else 3 }
        val newIdx = (currentIdx + delta).coerceIn(0, sizes.lastIndex)
        if (newIdx != currentIdx) {
            settings = settings.copy(fontSizeSp = sizes[newIdx])
            settingsRepo.save(settings)
            renderSettings()
        } else if (delta > 0 && currentIdx == sizes.lastIndex) {
            // Wrap around only on OK click? Keep clamped for predictable stepping
            renderSettings()
        }
    }

    private fun toggleFontFamily() {
        settings = settings.copy(useMonospace = !settings.useMonospace)
        settingsRepo.save(settings)
        renderSettings()
    }

    private fun toggleWordWrap() {
        settings = settings.copy(wordWrap = !settings.wordWrap)
        settingsRepo.save(settings)
        renderSettings()
    }

    private fun toggleTheme() {
        settings = settings.copy(darkTheme = !settings.darkTheme)
        settingsRepo.save(settings)
        recreate()
    }

    private fun stepEditorWidth(delta: Int) {
        val widths = SettingsRepository.ALLOWED_WIDTHS
        val currentIdx = widths.indexOf(settings.editorWidthPercent).let { if (it >= 0) it else 0 }
        val newIdx = (currentIdx + delta + widths.size) % widths.size
        settings = settings.copy(editorWidthPercent = widths[newIdx])
        settingsRepo.save(settings)
        renderSettings()
    }

    private fun renderSettings() {
        binding.tvFontSizeValue.text = "${settings.fontSizeSp} sp"
        binding.tvFontFamilyValue.text = getString(
            if (settings.useMonospace) R.string.settings_font_mono else R.string.settings_font_normal
        )
        binding.tvWordWrapValue.text = getString(
            if (settings.wordWrap) R.string.settings_on else R.string.settings_off
        )
        binding.tvThemeValue.text = getString(
            if (settings.darkTheme) R.string.settings_theme_dark else R.string.settings_theme_light
        )
        binding.tvEditorWidthValue.text = when (settings.editorWidthPercent) {
            85 -> getString(R.string.settings_width_85)
            70 -> getString(R.string.settings_width_70)
            50 -> getString(R.string.settings_width_50)
            else -> getString(R.string.settings_width_100)
        }

        // Update live preview
        val preview = binding.tvPreviewSample
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.fontSizeSp.toFloat())
        preview.typeface = if (settings.useMonospace) Typeface.MONOSPACE else Typeface.SANS_SERIF
        updatePreviewWrapLayout()
    }

    private fun updatePreviewWrapLayout() {
        val preview = binding.tvPreviewSample
        binding.previewHorizontalScroll.post {
            val containerWidth = (binding.previewHorizontalScroll.width -
                binding.previewHorizontalScroll.paddingLeft -
                binding.previewHorizontalScroll.paddingRight).coerceAtLeast(100)
            val lp = preview.layoutParams
            if (settings.wordWrap) {
                lp.width = containerWidth
                preview.layoutParams = lp
                preview.maxWidth = containerWidth
                preview.maxLines = Int.MAX_VALUE
                preview.setHorizontallyScrolling(false)
            } else {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                preview.layoutParams = lp
                preview.maxWidth = Int.MAX_VALUE
                preview.setHorizontallyScrolling(true)
            }
            preview.requestLayout()
        }
    }
}
