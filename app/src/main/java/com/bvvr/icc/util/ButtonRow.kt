package com.bvvr.icc.util

import android.view.View
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton

/**
 * 1.0.5: keeps a row of pill buttons tidy at any width and font scale.
 *
 * Visible buttons sit side by side with equal widths; when any label would not fit on one line
 * (narrow screen, large font, long translation) the row stacks them full width instead of wrapping
 * text, so buttons never clip and always have the same height.
 */
object ButtonRow {

    private class Original(val width: Int, val weight: Float, val start: Int, val end: Int, val top: Int)

    fun fit(row: LinearLayout) {
        if (row.width > 0) adjust(row)
        row.post { adjust(row) }
    }

    private fun adjust(row: LinearLayout) {
        val buttons = (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<MaterialButton>()
        buttons.forEach { b ->
            if (b.getTag(TAG_KEY) == null) {
                val lp = b.layoutParams as LinearLayout.LayoutParams
                b.setTag(TAG_KEY, Original(lp.width, lp.weight, lp.marginStart, lp.marginEnd, lp.topMargin))
            }
        }
        val visible = buttons.filter { it.visibility == View.VISIBLE }
        val available = row.width - row.paddingLeft - row.paddingRight
        val stack = visible.size > 1 && available > 0 && run {
            val gaps = visible.sumOf { b -> (b.getTag(TAG_KEY) as Original).let { it.start + it.end } }
            val perButton = (available - gaps) / visible.size
            visible.any { required(it) > perButton }
        }
        if (stack) {
            row.orientation = LinearLayout.VERTICAL
            visible.forEachIndexed { i, b ->
                val lp = b.layoutParams as LinearLayout.LayoutParams
                lp.width = LinearLayout.LayoutParams.MATCH_PARENT
                lp.weight = 0f
                lp.marginStart = 0
                lp.marginEnd = 0
                lp.topMargin = if (i == 0) 0 else (12 * row.resources.displayMetrics.density).toInt()
                b.layoutParams = lp
            }
        } else if (row.orientation != LinearLayout.HORIZONTAL || buttons.any { (it.layoutParams as LinearLayout.LayoutParams).weight == 0f }) {
            row.orientation = LinearLayout.HORIZONTAL
            buttons.forEach { b ->
                val o = b.getTag(TAG_KEY) as Original
                val lp = b.layoutParams as LinearLayout.LayoutParams
                lp.width = o.width
                lp.weight = o.weight
                lp.marginStart = o.start
                lp.marginEnd = o.end
                lp.topMargin = o.top
                b.layoutParams = lp
            }
        }
    }

    /** Width a button needs to show its label on a single line. */
    private fun required(b: MaterialButton): Int {
        val text = b.text?.toString().orEmpty()
        val textWidth = b.paint.measureText(text)
        val icon = if (b.icon != null) b.iconSize.takeIf { it > 0 } ?: (b.icon?.intrinsicWidth ?: 0) else 0
        val iconGap = if (b.icon != null && text.isNotEmpty()) b.iconPadding else 0
        return (textWidth + icon + iconGap + b.paddingStart + b.paddingEnd).toInt() + 1
    }

    private val TAG_KEY = com.bvvr.icc.R.id.button_row_original
}
