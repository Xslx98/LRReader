package com.lanraragi.reader.ui.scene.gallery.list

import android.view.View
import com.lanraragi.reader.widget.SimpleRatingView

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

/**
 * Binds a card's rating slot (gallery list, history, downloads): [stars] set
 * to [rating], or the [unrated] "Not rated" text, per [ratingDisplay]; both
 * GONE when [show] is off.
 */
fun bindRatingSlot(stars: SimpleRatingView?, unrated: View?, rating: Float, show: Boolean) {
    val display = ratingDisplay(rating, show)
    stars?.visibility = if (display == RatingDisplay.STARS) View.VISIBLE else View.GONE
    unrated?.visibility = if (display == RatingDisplay.UNRATED) View.VISIBLE else View.GONE
    if (display == RatingDisplay.STARS) stars?.setRating(rating)
}
