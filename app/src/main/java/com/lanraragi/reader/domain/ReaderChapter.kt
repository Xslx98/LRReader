package com.lanraragi.reader.domain

/**
 * One row of the reader's chapter list.
 *
 * @property title may be blank: the UI shows a fallback title
 * @property page0 the reader's 0-indexed page to jump to (global in a tank session)
 * @property depth 0 for an archive chapter or a tank member, 1 for a chapter inside a member
 * @property pageCount a tank member's pages; 0 for a chapter, which has no length of its own
 */
data class ReaderChapter(
    val title: String,
    val page0: Int,
    val depth: Int = 0,
    val pageCount: Int = 0,
) {
    /** The 1-indexed page of [readerPage0] inside this tank member, or 0 when it is not in it. */
    fun pageInside(readerPage0: Int): Int {
        val local0 = readerPage0 - page0
        return if (local0 in 0 until pageCount) local0 + 1 else 0
    }
}

/**
 * What a reader session currently offers as its chapter list.
 *
 * @property alwaysOffered the entry point shows even with no [entries] yet (tank sessions)
 * @property loading more entries are on their way
 * @property failed the last load failed; [entries] holds what is known without it
 */
data class ReaderChapterList(
    val entries: List<ReaderChapter> = emptyList(),
    val alwaysOffered: Boolean = false,
    val loading: Boolean = false,
    val failed: Boolean = false,
) {
    val showEntryPoint: Boolean get() = alwaysOffered || entries.isNotEmpty()
}

