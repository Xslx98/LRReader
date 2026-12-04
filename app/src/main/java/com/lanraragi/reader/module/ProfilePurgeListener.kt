package com.lanraragi.reader.module

/**
 * A server profile that was just deleted. [baseUrl] has no trailing slash,
 * the form per-server stores key their entries by.
 */
data class DeletedServerProfile(val id: Long, val baseUrl: String)

/**
 * Per-profile state outside Room (stores, outboxes, disk caches, launcher
 * shortcuts, widgets) that must go when its server profile is deleted
 * (audit SEC-16, C22).
 *
 * The `server` package cannot see the packages that own such state (rule
 * D15), so they are registered with
 * [com.lanraragi.reader.ServiceRegistry.registerProfilePurgeListener], all in
 * one place: `ProfilePurgeRegistrations`. A new per-profile store adds its
 * line there.
 */
fun interface ProfilePurgeListener {

    /**
     * Called on a background thread after the profile's Room rows are gone.
     * A throw is logged and does not stop the other listeners.
     */
    fun onProfileDeleted(profile: DeletedServerProfile)
}
