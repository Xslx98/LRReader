package com.lanraragi.reader.download.search

import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.toDownloadInfoView
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.testArchive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Downloads page search matched tags against a list nothing ever filled,
 * so searching by tag never found anything. It now matches the view's
 * namespaced tags, built here through the real producer.
 */
class DownloadSearchMatcherTest {

    private val info = testArchive(
        arcid = "a".repeat(40),
        title = "Mock Archive 3",
        tags = mapOf(
            "artist" to listOf("mock3"),
            "language" to listOf("english"),
            "misc" to listOf("full color"),
        ),
        pagecount = 3,
        filename = "m.zip",
    ).toDownloadInfoView()

    @Test
    fun matchesATagByNamespaceAndValueOrByValueAlone() {
        assertTrue(DownloadSearchMatcher("artist:mock3").matches(info))
        assertTrue(DownloadSearchMatcher("Mock3").matches(info))
        assertTrue(DownloadSearchMatcher("full color").matches(info))
    }

    @Test
    fun everyCommaSeparatedTermMustMatch() {
        assertTrue(DownloadSearchMatcher("artist:mock3, language:english").matches(info))
        assertFalse(DownloadSearchMatcher("artist:mock3, language:japanese").matches(info))
    }

    @Test
    fun matchesTheTitleIgnoringCase() {
        assertTrue(DownloadSearchMatcher("archive 3").matches(info))
    }

    @Test
    fun aValueUnderAnotherNamespaceDoesNotMatchAQualifiedTerm() {
        assertFalse(DownloadSearchMatcher("artist:english").matches(info))
        assertFalse(DownloadSearchMatcher("nothing").matches(info))
    }

    @Test
    fun oneQueryKeepsFirstColonWhitespaceAndWholeTitleSemantics() {
        val query = DownloadSearchMatcher(" artist : A:B , , :foo ")
        assertTrue(query.matches(DownloadInfo().apply { simpleTags = arrayOf(" Artist : a:b  ", " :Foo ") }))
        assertFalse(query.matches(DownloadInfo().apply { simpleTags = arrayOf("artist:a", ":foo") }))
        assertTrue(query.matches(DownloadInfo().apply { title = "prefix artist : a:b , , :foo!" }))
        assertFalse(DownloadSearchMatcher(", ,").matches(info))
        assertTrue(DownloadSearchMatcher("  ").matches(DownloadInfo()))
        assertTrue(DownloadSearchMatcher("\u3000foo").matches(DownloadInfo().apply {
            simpleTags = arrayOf("\u3000artist :\u3000foo\u3000")
        }))
    }
}
