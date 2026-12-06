package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.TagGroup
import org.junit.Assert.assertEquals
import org.junit.Test

class TankMemberTagsTest {

    @Test
    fun of_groupsTheMembersTagsInFirstSeenOrderDedupedCaseInsensitively() {
        val members = listOf(
            member("artist" to listOf("Foo"), "parody" to listOf("p")),
            member("artist" to listOf("foo", "bar"), "misc" to listOf("x")),
        )

        assertEquals(
            listOf(
                TagGroup("artist", listOf("Foo", "bar")),
                TagGroup("parody", listOf("p")),
                TagGroup("misc", listOf("x")),
            ),
            TankMemberTags.of("", members),
        )
    }

    @Test
    fun of_dropsWhatTheTankHoldsItself() {
        val members = listOf(member("artist" to listOf("foo", "bar"), "misc" to listOf("x")))

        assertEquals(
            listOf(TagGroup("artist", listOf("bar"))),
            TankMemberTags.of("ARTIST:Foo, x", members),
        )
    }

    @Test
    fun of_dropsPerArchiveFacts() {
        val members = listOf(
            member(
                "rating" to listOf("⭐⭐"),
                "date_added" to listOf("1700000000"),
                "timestamp" to listOf("1700000000"),
                "source" to listOf("example"),
                "language" to listOf("english"),
            ),
        )

        assertEquals(listOf(TagGroup("language", listOf("english"))), TankMemberTags.of("", members))
    }

    @Test
    fun of_noMembers_isEmpty() {
        assertEquals(emptyList<TagGroup>(), TankMemberTags.of("artist:a", emptyList()))
    }

    private fun member(vararg tags: Pair<String, List<String>>) = Archive(
        arcid = "a".repeat(40), title = "t", tags = linkedMapOf(*tags), pagecount = 1, progress = 0,
        extension = "zip", filename = "a.zip", thumbnailUrl = "", rating = -1f, isnew = false,
        lastreadtime = 0L, serverProfileId = 0L,
    )
}
