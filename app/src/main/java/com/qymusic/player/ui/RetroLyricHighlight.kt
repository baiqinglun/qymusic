package com.qymusic.player.ui

import androidx.compose.ui.geometry.Rect

/** 完成区与推进区共享同一个字符单元，避免两种选区几何在字符边界不一致。 */
internal data class RetroLyricCell(
    val startOffset: Int,
    val endOffset: Int,
    val bounds: Rect,
    val rightToLeft: Boolean = false,
)

internal fun retroHighlightRects(cells: List<RetroLyricCell>, cursor: RetroLyricCursor): List<Rect> =
    buildList {
        for (cell in cells) {
            if (cell.endOffset <= cursor.completedOffset) {
                add(cell.bounds)
            } else if (cell.startOffset == cursor.completedOffset &&
                cell.endOffset <= cursor.nextOffset && cursor.fraction > 0f
            ) {
                val width = cell.bounds.width * cursor.fraction.coerceIn(0f, 1f)
                add(if (cell.rightToLeft) {
                    Rect(cell.bounds.right - width, cell.bounds.top, cell.bounds.right, cell.bounds.bottom)
                } else {
                    Rect(cell.bounds.left, cell.bounds.top, cell.bounds.left + width, cell.bounds.bottom)
                })
            }
        }
    }

/** 以首行文字的视觉位置为基准，随各行基线平移，避免行距分配不同导致偏移。 */
internal fun retroTextCellBounds(
    bounds: Rect,
    textHeight: Float,
    firstLineBounds: Rect,
    firstBaseline: Float,
    lineBaseline: Float,
): Rect {
    val height = textHeight.coerceIn(0f, firstLineBounds.height)
    val top = firstLineBounds.center.y - height / 2f + lineBaseline - firstBaseline
    return Rect(bounds.left, top, bounds.right, top + height)
}
