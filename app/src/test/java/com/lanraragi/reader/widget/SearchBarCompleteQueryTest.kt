package com.lanraragi.reader.widget

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a picked suggestion does to the query: only what was typed for it is replaced. */
class SearchBarCompleteQueryTest {

    private fun pickServerTag(text: String, term: String) =
        SearchBar.completeQuery(text, SearchBar.lastTerm(text), term)

    private fun pickDatasetTag(text: String, term: String): String {
        val keyword = SearchBar.datasetKeyword(text, enabled = true).orEmpty()
        return SearchBar.completeQuery(text, SearchBar.typedFor(term.removeSuffix("$"), text, keyword), term)
    }

    @Test
    fun `the first tag replaces what was typed, spaces included`() {
        assertEquals("female:dark skin$", pickServerTag("female:dark sk", "female:dark skin$"))
        assertEquals("female:dark skin$", pickDatasetTag("dark sk ", "female:dark skin$"))
    }

    @Test
    fun `a later tag joins the earlier ones by a comma`() {
        assertEquals("artist:a$, female:glasses$", pickServerTag("artist:a$, gla", "female:glasses$"))
        assertEquals("artist:a$, female:glasses$", pickServerTag("artist:a$,gla", "female:glasses$"))
        assertEquals("artist:a$, b, female:glasses$", pickDatasetTag("artist:a$, b,  gla", "female:glasses$"))
    }

    @Test
    fun `a space after a picked tag starts the next term too`() {
        assertEquals("gla", SearchBar.lastTerm("artist:a$ gla"))
        assertEquals("artist:a$, female:glasses$", pickServerTag("artist:a$ gla", "female:glasses$"))
    }

    @Test
    fun `a half-typed tag of several words is replaced as a whole`() {
        assertEquals("female:dark skin$", pickDatasetTag("female:dark sk", "female:dark skin$"))
        assertEquals("a, female:dark skin$", pickDatasetTag("a, Female:dark sk", "female:dark skin$"))
    }

    @Test
    fun `free words after a typed tag leave that tag in the query`() {
        assertEquals("artist:foo, female:glasses$", pickDatasetTag("artist:foo gla", "female:glasses$"))
    }
}
