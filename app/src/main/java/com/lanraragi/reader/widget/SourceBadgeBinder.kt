package com.lanraragi.reader.widget

import android.content.Context
import android.content.res.ColorStateList
import android.util.SparseArray
import android.view.View
import android.widget.TextView
import androidx.lifecycle.LifecycleOwner
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.ui.collectFlow

/**
 * Bind a source-server origin badge onto a [TextView].
 *
 * Shared by the download list (every row carries one) and the detail
 * header (visible only when the archive's source profile differs from
 * the active profile, so the user understands why a cross-server item
 * may behave differently). Both surfaces use the same drawable
 * ([R.drawable.lrr_server_badge_bg]) and the same per-profile colour
 * pairs (defined in [SERVER_BADGE_ATTR_PAIRS]) so a profile chosen by
 * the user keeps the same visual identity wherever it appears.
 *
 * Resolution goes through
 * [com.lanraragi.reader.server.ProfileLookupCache], the same in-
 * memory snapshot the auth interceptor consults. Callers collect its
 * `snapshot` and re-bind, so a rename or delete shows without a state
 * change. Until the first snapshot has loaded (cold start) a miss proves
 * nothing, so the badge is hidden instead of reading "source deleted".
 *
 * @param badge target view; visibility is set to [View.VISIBLE] on
 *   success, [View.GONE] while the profiles are not loaded yet.
 * @param serverProfileId archive's server profile id (0 = legacy row
 *   that pre-dates the multi-profile schema; falls back to the active
 *   profile, mirroring the download-list legacy attribution).
 * @return the resolved profile name (or null when none could be
 *   attributed) so callers that need to compare against the active
 *   profile name don't have to repeat the cache lookup.
 */
fun bindSourceServerBadge(badge: TextView, serverProfileId: Long): String? {
    val context: Context = badge.context
    if (!ServiceRegistry.dataModule.profileLookupCache.isLoaded) {
        badge.visibility = View.GONE
        return null
    }

    val profile = resolveSourceProfile(serverProfileId)
    val bgColor: Int
    val fgColor: Int
    val resolvedName: String?
    if (profile == null) {
        badge.text = context.getString(R.string.lrr_download_source_deleted)
        bgColor = context.attrColor(androidx.appcompat.R.attr.colorError)
        fgColor = context.attrColor(com.google.android.material.R.attr.colorOnError)
        resolvedName = null
    } else {
        badge.text = profile.name
        val (bgAttr, fgAttr) = attrPairForProfile(profile.id)
        bgColor = context.attrColor(bgAttr)
        fgColor = context.attrColor(fgAttr)
        resolvedName = profile.name
    }

    // Set the shape once per view; recycled holders keep their instance.
    // Colour goes through view-level backgroundTintList — the View
    // mutates its own background before applying a tint, so per-holder
    // tint isolation holds without inflating + mutate()-copying a fresh
    // drawable on every bind (the old full-bind allocation churn).
    if (badge.background == null) {
        badge.setBackgroundResource(R.drawable.lrr_server_badge_bg)
    }
    badge.backgroundTintList = badgeTintFor(bgColor)
    badge.setTextColor(fgColor)
    badge.visibility = View.VISIBLE
    return resolvedName
}

/**
 * Keeps a page header's cross-server badge (the tank detail page) bound
 * for [owner]'s started lifetime: re-binds on every profile snapshot
 * emission, so a badge bound before the profiles loaded (cold start) shows
 * once they do, and a rename or delete shows without a state change. The
 * badge is shown only when [sourceProfileId], read the way
 * [effectiveSourceProfileId] reads it, is not the active profile.
 */
fun collectCrossServerSourceBadge(owner: LifecycleOwner, badge: TextView, sourceProfileId: Long) {
    collectFlow(owner, ServiceRegistry.dataModule.profileLookupCache.snapshot) {
        val activeId = ServerSession.getActiveProfileId()
        val sid = effectiveSourceProfileId(sourceProfileId, activeId)
        if (sid != 0L && sid != activeId) {
            bindSourceServerBadge(badge, sid)
        } else {
            badge.visibility = View.GONE
        }
    }
}

/**
 * The profile a row's [serverProfileId] names, or null when that profile
 * is gone (or the profiles have not loaded yet). Shared by the badge and
 * the detail page's download-button source label so both attribute a row
 * the same way.
 */
fun resolveSourceProfile(serverProfileId: Long): ServerProfile? =
    ServiceRegistry.dataModule.profileLookupCache.findById(
        effectiveSourceProfileId(serverProfileId, ServerSession.getActiveProfileId())
    )

/**
 * The one place that says what a source id of 0 means: a legacy row (from
 * before the multi-profile schema) or a page without a source belongs to
 * the active profile, best effort. With no active profile either the id
 * stays 0, which no profile has, so a lookup falls through to orphan.
 */
fun effectiveSourceProfileId(serverProfileId: Long, activeProfileId: Long?): Long =
    if (serverProfileId == 0L) activeProfileId ?: 0L else serverProfileId

/**
 * ColorStateList instances are immutable — cache one per colour int
 * (8 palette slots + error, more only across theme changes) instead of
 * allocating ColorStateList.valueOf per bind. Main-thread only, like
 * every caller of [bindSourceServerBadge].
 */
private val badgeTintCache = SparseArray<ColorStateList>()

private fun badgeTintFor(color: Int): ColorStateList {
    badgeTintCache.get(color)?.let { return it }
    return ColorStateList.valueOf(color).also { badgeTintCache.put(color, it) }
}

/**
 * Map a server profile id to one of the [SERVER_BADGE_ATTR_PAIRS]
 * (bg-attr, fg-attr) tuples. id is the Room autoGenerate primary key
 * (Long, starts at 1, never changes), so the modulo result is stable
 * across renames and survives on-device data unchanged.
 *
 * Wraparound (>8 profiles) is acceptable: practical setups have 1-3
 * profiles, and even at 9+ the duplicate slot is far better UX than
 * the prior "everything green" baseline.
 */
private fun attrPairForProfile(profileId: Long): Pair<Int, Int> {
    val idx = ((profileId - 1L).rem(SERVER_BADGE_ATTR_PAIRS.size).toInt() +
        SERVER_BADGE_ATTR_PAIRS.size) % SERVER_BADGE_ATTR_PAIRS.size
    return SERVER_BADGE_ATTR_PAIRS[idx]
}

/**
 * Eight (background, foreground) attribute pairs. Each base theme
 * (Light / Dark) supplies its own variant — see
 * attrs.xml + themes.xml + colors.xml. Indexed by
 * `(profileId - 1) % size` in [attrPairForProfile].
 */
private val SERVER_BADGE_ATTR_PAIRS = arrayOf(
    R.attr.serverBadge0Bg to R.attr.serverBadge0Fg,
    R.attr.serverBadge1Bg to R.attr.serverBadge1Fg,
    R.attr.serverBadge2Bg to R.attr.serverBadge2Fg,
    R.attr.serverBadge3Bg to R.attr.serverBadge3Fg,
    R.attr.serverBadge4Bg to R.attr.serverBadge4Fg,
    R.attr.serverBadge5Bg to R.attr.serverBadge5Fg,
    R.attr.serverBadge6Bg to R.attr.serverBadge6Fg,
    R.attr.serverBadge7Bg to R.attr.serverBadge7Fg,
)
