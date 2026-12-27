package com.lanraragi.reader.client.api.data

import kotlinx.serialization.Serializable

/** Ordered paths returned by GET /api/archives/:id/files. */
@Serializable
internal class LRRFileList(val pages: Array<String>? = null)
