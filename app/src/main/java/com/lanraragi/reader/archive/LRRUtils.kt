/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lanraragi.reader.archive

import android.graphics.Color
import java.util.regex.Pattern

object LRRUtils {
    @JvmField
    val NONE: Int = -1 // Use it for homepage
    const val UNKNOWN: Int = 0x400

    @JvmField
    val ALL_CATEGORY: Int = UNKNOWN - 1

    //DOUJINSHI|MANGA|ARTIST_CG|GAME_CG|WESTERN|NON_H|IMAGE_SET|COSPLAY|ASIAN_PORN|MISC;
    const val BG_COLOR_DOUJINSHI: Int = -0xbbcca
    const val BG_COLOR_MANGA: Int = -0x6800
    const val BG_COLOR_ARTIST_CG: Int = -0x43fd3
    const val BG_COLOR_GAME_CG: Int = -0xb350b0
    const val BG_COLOR_WESTERN: Int = -0x743cb6
    const val BG_COLOR_NON_H: Int = -0xde690d
    const val BG_COLOR_IMAGE_SET: Int = -0xc0ae4b
    const val BG_COLOR_COSPLAY: Int = -0x63d850
    const val BG_COLOR_ASIAN_PORN: Int = -0x6a8a33
    const val BG_COLOR_MISC: Int = -0xf9d6e
    val BG_COLOR_UNKNOWN: Int = Color.BLACK

    // Remove [XXX], (XXX), {XXX}, ~XXX~ stuff. In both patterns the repeated
    // group takes one whitespace character per round and never gives a round
    // back (possessive): the same strings match, without exponential
    // backtracking on long runs of spaces (CodeQL #10).
    val PATTERN_TITLE_PREFIX: Pattern = Pattern.compile(
        "^(?:(?:\\([^\\)]*\\))|(?:\\[[^\\]]*\\])|(?:\\{[^\\}]*\\})|(?:~[^~]*~)|\\s)*+"
    )

    // Remove [XXX], (XXX), {XXX}, ~XXX~ stuff and something like ch. 1-23
    val PATTERN_TITLE_SUFFIX: Pattern = Pattern.compile(
        "(?:\\s+ch.[\\s\\d-]++)?(?:(?:\\([^\\)]*\\))|(?:\\[[^\\]]*\\])|(?:\\{[^\\}]*\\})|(?:~[^~]*~)|\\s)*+$",
        Pattern.CASE_INSENSITIVE
    )

    private val CATEGORY_VALUES = intArrayOf(
        LegacyCategoryConfig.MISC,
        LegacyCategoryConfig.DOUJINSHI,
        LegacyCategoryConfig.MANGA,
        LegacyCategoryConfig.ARTIST_CG,
        LegacyCategoryConfig.GAME_CG,
        LegacyCategoryConfig.IMAGE_SET,
        LegacyCategoryConfig.COSPLAY,
        LegacyCategoryConfig.ASIAN_PORN,
        LegacyCategoryConfig.NON_H,
        LegacyCategoryConfig.WESTERN,
        UNKNOWN
    )

    private val CATEGORY_STRINGS = arrayOf<Array<String>?>(
        arrayOf<String>("misc"),
        arrayOf<String>("doujinshi"),
        arrayOf<String>("manga"),
        arrayOf<String>("artistcg", "Artist CG Sets", "Artist CG"),
        arrayOf<String>("gamecg", "Game CG Sets", "Game CG"),
        arrayOf<String>("imageset", "Image Sets", "Image Set"),
        arrayOf<String>("cosplay"),
        arrayOf<String>("asianporn", "Asian Porn"),
        arrayOf<String>("non-h"),
        arrayOf<String>("western"),
        arrayOf<String>("unknown")
    )

    @JvmStatic
    fun getCategory(type: String?): Int {
        var i: Int
        i = 0
        while (i < CATEGORY_STRINGS.size - 1) {
            for (str in CATEGORY_STRINGS[i]!!) if (str.equals(
                    type,
                    ignoreCase = true
                )
            ) return CATEGORY_VALUES[i]
            i++
        }

        return CATEGORY_VALUES[i]
    }

    @JvmStatic
    fun getCategory(type: Int): String? {
        var i: Int
        i = 0
        while (i < CATEGORY_VALUES.size - 1) {
            if (CATEGORY_VALUES[i] == type) break
            i++
        }
        return CATEGORY_STRINGS[i]!![0]
    }

    @JvmStatic
    fun getCategoryColor(category: Int): Int {
        when (category) {
            LegacyCategoryConfig.DOUJINSHI -> return BG_COLOR_DOUJINSHI
            LegacyCategoryConfig.MANGA -> return BG_COLOR_MANGA
            LegacyCategoryConfig.ARTIST_CG -> return BG_COLOR_ARTIST_CG
            LegacyCategoryConfig.GAME_CG -> return BG_COLOR_GAME_CG
            LegacyCategoryConfig.WESTERN -> return BG_COLOR_WESTERN
            LegacyCategoryConfig.NON_H -> return BG_COLOR_NON_H
            LegacyCategoryConfig.IMAGE_SET -> return BG_COLOR_IMAGE_SET
            LegacyCategoryConfig.COSPLAY -> return BG_COLOR_COSPLAY
            LegacyCategoryConfig.ASIAN_PORN -> return BG_COLOR_ASIAN_PORN
            LegacyCategoryConfig.MISC -> return BG_COLOR_MISC
            else -> return BG_COLOR_UNKNOWN
        }
    }

    @JvmStatic
    fun extractTitle(title: String?): String? {
        var title = title
        if (null == title) {
            return null
        }
        title = PATTERN_TITLE_PREFIX.matcher(title).replaceFirst("")
        title = PATTERN_TITLE_SUFFIX.matcher(title).replaceFirst("")
        // Sometimes title is combined by romaji and english translation.
        // Only need romaji.
        // EH-LEGACY: pipe '|' may not always mean tag separator in all contexts
        val index = title.indexOf('|')
        if (index >= 0) {
            title = title.substring(0, index)
        }
        if (title.isEmpty()) {
            return null
        } else {
            return title
        }
    }
}
