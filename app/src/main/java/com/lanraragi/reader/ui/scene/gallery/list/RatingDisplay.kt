package com.lanraragi.reader.ui.scene.gallery.list

/** What a gallery list card shows in its rating slot. */
enum class RatingDisplay { STARS, UNRATED, HIDDEN }

/**
 * Stars only for a real rating; an unrated row (0, or no rating at all) shows
 * "Not rated" text instead of five empty stars (owner ruling 2026-12-06), the
 * detail header's rule. [show] is the "show gallery rating" setting.
 */
fun ratingDisplay(rating: Float, show: Boolean): RatingDisplay = when {
    !show -> RatingDisplay.HIDDEN
    rating > 0f -> RatingDisplay.STARS
    else -> RatingDisplay.UNRATED
}
