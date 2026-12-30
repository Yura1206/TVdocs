package com.tvtextor.app.ui

import android.app.Dialog
import android.content.Context
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.tvtextor.app.R

data class TvMenuItem(
    val id: String,
    val label: String,
    @DrawableRes val iconRes: Int,
    val shortcutHint: String = "",
    val action: () -> Unit
)

/**
 * TV-friendly context menu dialog navigable with D-pad UP/DOWN + OK and clickable by Air Mouse.
 * Scales +20% larger when no text is selected (fewer items), and uses a compact window with
 * slightly larger readable fonts when text is already selected (more items).
 */
class TvContextMenuDialog(
    private val context: Context,
    private val title: String,
    private val items: List<TvMenuItem>,
    private val hasSelection: Boolean = false,
    private val onDismissCallback: (() -> Unit)? = null
) {
    private var dialog: Dialog? = null

    fun show() {
        if (items.isEmpty()) return

        val density = context.resources.displayMetrics.density
        val dialogWidthPx = if (hasSelection) (356 * density).toInt() else (408 * density).toInt()
        val rowHeightPx = if (hasSelection) (44 * density).toInt() else (53 * density).toInt()
        val iconSizePx = if (hasSelection) (20 * density).toInt() else (24 * density).toInt()
        val titleSizeSp = if (hasSelection) 17.5f else 19.5f
        val labelSizeSp = if (hasSelection) 16.5f else 18f
        val shortcutSizeSp = if (hasSelection) 13f else 14.5f

        val d = Dialog(context, R.style.TvDialogTheme)
        val inflater = LayoutInflater.from(context)
        val root = inflater.inflate(R.layout.dialog_context_menu, null)
        val titleView = root.findViewById<TextView>(R.id.tvMenuTitle)
        titleView.text = title
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSizeSp)

        val container = root.findViewById<LinearLayout>(R.id.menuItemsContainer)

        var firstItemView: View? = null
        for (item in items) {
            val row = inflater.inflate(R.layout.item_context_menu, container, false)
            val rowLp = row.layoutParams as LinearLayout.LayoutParams
            rowLp.height = rowHeightPx
            row.layoutParams = rowLp

            val iconView = row.findViewById<ImageView>(R.id.itemIcon)
            val iconLp = iconView.layoutParams
            iconLp.width = iconSizePx
            iconLp.height = iconSizePx
            iconView.layoutParams = iconLp
            iconView.setImageResource(item.iconRes)

            val labelView = row.findViewById<TextView>(R.id.itemLabel)
            labelView.text = item.label
            labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSizeSp)

            val shortcutView = row.findViewById<TextView>(R.id.itemShortcut)
            if (item.shortcutHint.isNotBlank()) {
                shortcutView.text = item.shortcutHint
                shortcutView.setTextSize(TypedValue.COMPLEX_UNIT_SP, shortcutSizeSp)
                shortcutView.visibility = View.VISIBLE
            } else {
                shortcutView.visibility = View.GONE
            }
            row.tag = item.id
            row.setOnClickListener {
                d.dismiss()
                item.action.invoke()
            }
            container.addView(row)
            if (firstItemView == null) {
                firstItemView = row
            }
        }

        d.setContentView(root, ViewGroup.LayoutParams(dialogWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        d.setCanceledOnTouchOutside(true)
        d.setOnDismissListener {
            onDismissCallback?.invoke()
        }
        d.show()
        firstItemView?.post { firstItemView.requestFocus() }
        dialog = d
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }
}
