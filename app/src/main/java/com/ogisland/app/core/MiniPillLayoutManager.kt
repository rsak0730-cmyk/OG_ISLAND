package com.ogisland.app.core

import kotlin.math.ceil
import kotlin.math.min

/** Pure spacing and overflow rules shared by the Canvas renderer and overlay-window measurement. */
object MiniPillLayoutManager {
    const val COLUMN_COUNT = 3
    const val MAX_EXPANDED_ITEMS = 12
    const val MAX_CHIP_WIDTH_DP = 112f
    const val CHIP_HEIGHT_DP = 28f
    const val CHIP_GAP_DP = 6f
    const val ROW_GAP_DP = 5f
    const val HORIZONTAL_INSET_DP = 9f
    const val STRIP_TOP_GAP_DP = 8f

    enum class CellKind { ACTIVITY, MORE, BACK }

    data class CellSpec(
        val kind: CellKind,
        /** Index into the full, priority-ordered secondary activity list for ACTIVITY cells. */
        val itemIndex: Int? = null,
    )

    data class Measurement(
        val cells: List<CellSpec>,
        val rowCount: Int,
        val visibleItemCount: Int,
        val overflowCount: Int,
        val pageStart: Int,
        val nextPageStart: Int?,
        val hasPreviousPage: Boolean,
    )

    data class Cell(
        val kind: CellKind,
        val itemIndex: Int?,
        val bounds: CellBounds,
    )

    data class CellBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    data class Layout(
        val cells: List<Cell>,
        val measurement: Measurement,
        val chipWidthPx: Float,
        val columnGapPx: Float,
        val rowGapPx: Float,
    )

    /**
     * Measures a compact row (three slots), the standard expanded row set (six slots), or the
     * explicit overflow list (twelve slots). Long lists page with visible back/more controls.
     */
    fun measure(
        itemCount: Int,
        expanded: Boolean,
        showAll: Boolean = false,
        pageStart: Int = 0,
    ): Measurement {
        val count = itemCount.coerceAtLeast(0)
        val capacity = when {
            showAll -> MAX_EXPANDED_ITEMS
            expanded -> 6
            else -> COLUMN_COUNT
        }
        val start = if (showAll) pageStart.coerceIn(0, count) else 0
        val hasPreviousPage = showAll && start > 0
        val remaining = count - start
        val itemSlotsBeforeOverflow = (capacity - if (hasPreviousPage) 1 else 0).coerceAtLeast(0)
        val hasMore = remaining > itemSlotsBeforeOverflow
        val itemSlots = (itemSlotsBeforeOverflow - if (hasMore) 1 else 0).coerceAtLeast(0)
        val visibleItems = min(remaining, itemSlots)
        val cells = ArrayList<CellSpec>(capacity)
        if (hasPreviousPage) cells += CellSpec(CellKind.BACK)
        repeat(visibleItems) { offset -> cells += CellSpec(CellKind.ACTIVITY, start + offset) }
        if (hasMore) cells += CellSpec(CellKind.MORE)

        return Measurement(
            cells = cells,
            rowCount = if (cells.isEmpty()) 0 else ceil(cells.size / COLUMN_COUNT.toFloat()).toInt(),
            visibleItemCount = visibleItems,
            overflowCount = remaining - visibleItems,
            pageStart = start,
            nextPageStart = if (hasMore && visibleItems > 0) start + visibleItems else null,
            hasPreviousPage = hasPreviousPage,
        )
    }

    /** Positions measured cells in centered, non-overlapping rows inside the view's safe width. */
    fun layout(
        itemCount: Int,
        viewWidthPx: Float,
        centerXPx: Float,
        topPx: Float,
        densityScale: Float,
        expanded: Boolean,
        showAll: Boolean = false,
        pageStart: Int = 0,
    ): Layout {
        val measurement = measure(itemCount, expanded, showAll, pageStart)
        val cellCount = measurement.cells.size
        if (cellCount == 0) return Layout(emptyList(), measurement, 0f, 0f, 0f)

        val density = densityScale.coerceAtLeast(0.1f)
        val width = viewWidthPx.coerceAtLeast(1f)
        val maxColumns = min(COLUMN_COUNT, cellCount)
        val horizontalInset = HORIZONTAL_INSET_DP * density
        val usableWidth = (width - horizontalInset * 2f).coerceAtLeast(1f)
        val requestedGap = CHIP_GAP_DP * density
        val columnGap = if (maxColumns <= 1) 0f else min(
            requestedGap,
            ((usableWidth - 1f) / (maxColumns - 1)).coerceAtLeast(0f),
        )
        val chipWidth = min(
            MAX_CHIP_WIDTH_DP * density,
            ((usableWidth - columnGap * (maxColumns - 1)) / maxColumns).coerceAtLeast(0.1f),
        )
        val cellHeight = CHIP_HEIGHT_DP * density
        val rowGap = ROW_GAP_DP * density
        val cells = ArrayList<Cell>(cellCount)

        measurement.cells.forEachIndexed { index, spec ->
            val row = index / COLUMN_COUNT
            val column = index % COLUMN_COUNT
            val rowColumns = min(COLUMN_COUNT, cellCount - row * COLUMN_COUNT)
            val rowWidth = chipWidth * rowColumns + columnGap * (rowColumns - 1)
            val halfRowWidth = rowWidth / 2f
            val maximumCenter = (width - halfRowWidth).coerceAtLeast(halfRowWidth)
            val rowCenter = centerXPx.coerceIn(halfRowWidth, maximumCenter)
            val rowLeft = rowCenter - halfRowWidth
            val left = rowLeft + column * (chipWidth + columnGap)
            val top = topPx + row * (cellHeight + rowGap)
            cells += Cell(
                kind = spec.kind,
                itemIndex = spec.itemIndex,
                bounds = CellBounds(left, top, left + chipWidth, top + cellHeight),
            )
        }
        return Layout(cells, measurement, chipWidth, columnGap, rowGap)
    }

    /** Reserves the trailing status-indicator lane before the text is ellipsized. */
    fun labelMaxWidthPx(cellWidthPx: Float, densityScale: Float, hasStatusIndicator: Boolean): Float {
        val density = densityScale.coerceAtLeast(0.1f)
        val leadingContent = 26f * density
        val trailingContent = (if (hasStatusIndicator) 15f else 7f) * density
        return (cellWidthPx - leadingContent - trailingContent).coerceAtLeast(0f)
    }
}
