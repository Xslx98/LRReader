package com.lanraragi.reader.archive

import com.lanraragi.reader.client.api.LRRArchiveApi
import okhttp3.OkHttpClient

/**
 * Where a saved tag string goes. The tag editor edits ONE tag string; the
 * writer decides which server object owns it (an archive's metadata, or a
 * tankoubon's own `metadata.tags`, spec 2026-09-22 §4.4).
 */
interface TagWriter {
    suspend fun readStrict(client: OkHttpClient, baseUrl: String, id: String): String? = readRaw(client, baseUrl, id)

    suspend fun write(client: OkHttpClient, baseUrl: String, id: String, tags: String)

    /**
     * The object's current tag string as the server stores it, or null
     * when it cannot be read. Tells bare tags apart from explicit
     * `misc:` ones, which the grouped display model cannot.
     */
    suspend fun readRaw(client: OkHttpClient, baseUrl: String, id: String): String? = null
}

/**
 * An archive's tags. A member's edit is not copied into the tanks that
 * contain it: the server already shows member tags on the tank (0.9.80+).
 */
object ArchiveTagWriter : TagWriter {
    override suspend fun readStrict(client: OkHttpClient, baseUrl: String, id: String) =
        LRRArchiveApi.readBatchTags(client, baseUrl, id, tank = false)

    override suspend fun write(client: OkHttpClient, baseUrl: String, id: String, tags: String) {
        LRRArchiveApi.updateMetadata(client, baseUrl, id, tags = tags)
    }

    override suspend fun readRaw(client: OkHttpClient, baseUrl: String, id: String): String =
        LRRArchiveApi.getArchiveMetadata(client, baseUrl, id).tags
}
