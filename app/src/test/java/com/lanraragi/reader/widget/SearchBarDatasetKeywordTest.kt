package com.lanraragi.reader.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [SearchBar.datasetKeyword] decides what the tag translation dataset is
 * searched with. The dataset is E-Hentai's tag list, so a reader who turned
 * its suggestions off must get no keyword at all (the dataset is then never
 * scanned); otherwise it gets the trailing free words of the query.
 */
class SearchBarDatasetKeywordTest {

    @Test
    fun `free words after the last namespaced token feed the dataset`() {
        assertEquals("big brea", SearchBar.datasetKeyword("artist:foo big brea", enabled = true))
        assertEquals("touhou", SearchBar.datasetKeyword("touhou", enabled = true))
    }

    @Test
    fun `only the term after the last comma feeds the dataset`() {
        assertEquals("gl", SearchBar.datasetKeyword("female:stockings$, gl", enabled = true))
        assertEquals("gl", SearchBar.datasetKeyword("touhou,gl", enabled = true))
        assertNull(SearchBar.datasetKeyword("touhou,", enabled = true))
    }

    @Test
    fun `a query ending in a namespaced or quoted token has no dataset keyword`() {
        assertNull(SearchBar.datasetKeyword("artist:foo", enabled = true))
        assertNull(SearchBar.datasetKeyword("a\"foo$\"", enabled = true))
        assertNull(SearchBar.datasetKeyword("", enabled = true))
        assertNull(SearchBar.datasetKeyword("   ", enabled = true))
    }

    @Test
    fun `dataset suggestions turned off yield no keyword for any query`() {
        assertNull(SearchBar.datasetKeyword("touhou", enabled = false))
        assertNull(SearchBar.datasetKeyword("artist:foo big brea", enabled = false))
    }
}
