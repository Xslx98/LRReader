package com.lanraragi.reader.dao

/**
 * Repository for local-favorites-related database operations, backed
 * (post-L1) by [ArchiveLocalStateDao] / the unified
 * `ARCHIVE_LOCAL_STATE` table.
 *
 * Only the read that GalleryDetailViewModel uses is exposed; nothing
 * writes or removes a local favourite through this class.
 *
 * Registered as a lazy val in [com.lanraragi.reader.module.DataModule].
 */
class FavoritesRepository(
    private val dao: ArchiveLocalStateDao,
    @Suppress("UNUSED_PARAMETER") database: AppDatabase,
) {

    suspend fun containsLocalFavorite(arcid: String, profileId: Long): Boolean {
        return dao.favoriteCountForProfile(arcid, profileId) > 0
    }
}
