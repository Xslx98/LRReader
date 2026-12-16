package com.lanraragi.reader.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagParserTest {

    // ── parseLrrTagString ───────────────────────────────────────────────

    @Test
    fun `parseLrrTagString returns empty map for empty input`() {
        assertTrue(parseLrrTagString("").isEmpty())
    }

    @Test
    fun `parseLrrTagString groups tags by namespace preserving order`() {
        val parsed = parseLrrTagString("artist:foo, parody:bar, artist:baz, raw_tag")

        assertEquals(listOf("artist", "parody", "misc"), parsed.keys.toList())
        assertEquals(listOf("foo", "baz"), parsed["artist"])
        assertEquals(listOf("bar"), parsed["parody"])
        assertEquals(listOf("raw_tag"), parsed["misc"])
    }

    @Test
    fun `parseLrrTagString trims whitespace around namespace and value`() {
        val parsed = parseLrrTagString("  artist : foo  ,  bare  ")

        assertEquals(listOf("foo"), parsed["artist"])
        assertEquals(listOf("bare"), parsed["misc"])
    }

    @Test
    fun `parseLrrTagString skips empty entries from consecutive commas`() {
        val parsed = parseLrrTagString("artist:foo,,parody:bar,")

        assertEquals(listOf("foo"), parsed["artist"])
        assertEquals(listOf("bar"), parsed["parody"])
        assertEquals(2, parsed.size)
    }

    @Test
    fun `parseLrrTagString treats leading colon as a bare value`() {
        // ":value" has colonIdx == 0, which the parser treats as "no namespace"
        val parsed = parseLrrTagString(":value")
        assertEquals(listOf(":value"), parsed["misc"])
    }

    // ── groupFlatTags ───────────────────────────────────────────────────

    @Test
    fun `groupFlatTags returns empty map for null input`() {
        assertTrue(groupFlatTags(null).isEmpty())
    }

    @Test
    fun `groupFlatTags returns empty map for empty array`() {
        assertTrue(groupFlatTags(emptyArray()).isEmpty())
    }

    @Test
    fun `groupFlatTags groups items by namespace`() {
        val parsed = groupFlatTags(arrayOf("artist:foo", "artist:bar", "language:english", "tag"))

        assertEquals(listOf("artist", "language", "misc"), parsed.keys.toList())
        assertEquals(listOf("foo", "bar"), parsed["artist"])
        assertEquals(listOf("english"), parsed["language"])
        assertEquals(listOf("tag"), parsed["misc"])
    }

    // ── stripNamespace ──────────────────────────────────────────────────

    @Test
    fun `stripNamespace returns value portion when colon present`() {
        assertEquals("foo", stripNamespace("artist:foo"))
        assertEquals("english", stripNamespace("language:english"))
    }

    @Test
    fun `stripNamespace returns trimmed input when colon absent`() {
        assertEquals("bare", stripNamespace("bare"))
        assertEquals("bare", stripNamespace("  bare  "))
    }

    @Test
    fun `stripNamespace trims whitespace around value`() {
        assertEquals("foo", stripNamespace("artist:  foo  "))
    }

    // ---- round trip to the server string (audit 2026-09-22 A10) ----

    @Test
    fun toLrrTagString_writesBareTagsBackWithoutAPrefix() {
        val groups = parseLrrTagString("artist:foo, english, full color")
            .map { (ns, values) -> TagGroup(ns, values) }
        assertEquals("artist:foo, english, full color", toLrrTagString(groups, emptySet()))
    }

    @Test
    fun toLrrTagString_skipsBlankTagsAndEmptyGroups() {
        val groups = listOf(
            TagGroup("artist", listOf("picasso", "", "  ", "monet")),
            TagGroup("parody", emptyList()),
        )
        assertEquals("artist:picasso, artist:monet", toLrrTagString(groups, emptySet()))
        assertEquals("", toLrrTagString(emptyList(), emptySet()))
    }

    @Test
    fun toLrrTagString_keepsExplicitMiscTags() {
        val raw = "misc:kept, bare"
        val groups = parseLrrTagString(raw).map { (ns, values) -> TagGroup(ns, values) }
        val explicit = explicitlyNamespacedValues(raw, BARE_TAG_BUCKET)
        assertEquals(setOf("kept"), explicit)
        assertEquals("misc:kept, bare", toLrrTagString(groups, explicit))
    }

    @Test
    fun explicitlyNamespacedValues_matchesOnlyThatNamespace() {
        assertEquals(setOf("a", "b c"), explicitlyNamespacedValues("misc:a, misc: b c, artist:a, a", "misc"))
    }

    @Test
    fun splitNamespace_splitsAtTheFirstColonOnly() {
        assertEquals(listOf("artist", "re:zero"), splitNamespace("artist:re:zero").toList())
        assertEquals(listOf("english"), splitNamespace(" english ").toList())
        assertEquals(listOf(":odd"), splitNamespace(":odd").toList())
    }

    @Test
    fun mergeTagEdits_keepsServerChangesMadeWhileEditing() {
        val opened = "artist:a, full color"
        val edited = "artist:b, full color"
        val server = "artist:a, full color, rating:\u2b50\u2b50\u2b50"
        assertEquals(
            "full color, rating:\u2b50\u2b50\u2b50, artist:b",
            mergeTagEdits(opened, edited, server)
        )
    }

    @Test
    fun mergeTagEdits_noEditIsANoOpOnTheServerString() {
        assertEquals("x, y, z", mergeTagEdits("x, y", "x, y", "x, y, z"))
    }

    @Test
    fun `tagText writes a grouped tag as the server stores it`() {
        assertEquals("artist:re:zero", tagText("artist", "re:zero"))
        assertEquals("full color", tagText("misc", "full color"))
        // Both read back into the bucket they came from.
        assertEquals(":d", tagText("misc", ":d"))
        assertEquals("misc:a:b", tagText("misc", "a:b"))
    }
}
