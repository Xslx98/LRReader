package com.lanraragi.reader.reading

import com.lanraragi.framework.lib.image.PageFit
import com.lanraragi.framework.lib.image.ReaderSampling
import com.lanraragi.reader.settings.ReadingSettings as Defaults

/** A reader owns its layout for the lifetime of the book, including tank member transitions. */
data class ReaderLayout(
    val direction: Int, val scale: Int, val start: Int, val spread: Int,
    val firstAlone: Boolean, val split: Boolean, val straighten: Boolean,
) {
    val sampling = ReaderSampling(PageFit.of(direction, scale), split && Defaults.splitWideAllowed(direction, spread))

    val turnSideways get() = straighten && sampling.splitWide

    fun resolve(fields: Map<String, Int>) = copy(
        direction = fields[Defaults.KEY_READING_DIRECTION] ?: direction,
        scale = fields[Defaults.KEY_PAGE_SCALING] ?: scale,
        start = fields[Defaults.KEY_START_POSITION] ?: start,
        spread = fields[Defaults.KEY_SPREAD_READING] ?: spread,
        firstAlone = fields[Defaults.KEY_SPREAD_FIRST_PAGE_ALONE]?.let { it == 1 } ?: firstAlone,
        split = fields[Defaults.KEY_SPLIT_WIDE_PAGES]?.let { it == 1 } ?: split,
        straighten = fields[Defaults.KEY_STRAIGHTEN_SIDEWAYS]?.let { it == 1 } ?: straighten,
    )

    companion object {
        fun defaults() = ReaderLayout(
            Defaults.getReadingDirection(), Defaults.getPageScaling(), Defaults.getStartPosition(),
            Defaults.getSpreadReading(), Defaults.getSpreadFirstPageAlone(),
            Defaults.getSplitWidePages(), Defaults.getStraightenSideways(),
        )
    }
}
