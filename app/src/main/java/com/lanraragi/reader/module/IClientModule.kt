package com.lanraragi.reader.module

import coil3.ImageLoader
import com.lanraragi.reader.client.api.LRRTagCache

/**
 * Abstraction over [ClientModule] to allow ServiceRegistry consumers to depend on the
 * contract rather than the concrete implementation. Enables test-time substitution.
 */
interface IClientModule {

    /**
     * Coil image loader for archive covers and thumbnails, backed by the
     * network module's thumbnail client so the auth interceptor and server
     * trust apply.
     */
    val coverImageLoader: ImageLoader

    /** The active server's tag statistics: search suggestions and the library statistics. */
    val tagCache: LRRTagCache

    /** Clears the cover memory cache. Used under memory pressure. */
    fun clearMemoryCache()

    /**
     * Drops every cached cover, in memory and on disk, without building the
     * image loader for it. A profile delete calls it (audit C22); a profile
     * switch does not. Call off the main thread.
     */
    fun clearCoverCaches()
}
