package com.lanraragi.reader.reading

enum class ComicType { ORDINARY, STRIP }

/** Original zero-based page and uncropped display bounds, after EXIF correction. */
data class BodyPage(val index: Int, val width: Int, val height: Int) {
    val band: AspectBand
        get() {
            val h = height * 10L
            return when {
                height <= width -> AspectBand.LANDSCAPE
                h <= width * 18L -> AspectBand.PORTRAIT
                h < width * 23L -> AspectBand.WEAK
                h < width * 30L -> AspectBand.SUGGESTIVE
                h < width * 50L -> AspectBand.STRONG
                h < width * 100L -> AspectBand.EXTREME
                else -> AspectBand.LONG
            }
        }
}

enum class AspectBand { LANDSCAPE, PORTRAIT, WEAK, SUGGESTIVE, STRONG, EXTREME, LONG }

enum class GeometryConfidence { CLEAR, LIKELY, AMBIGUOUS, UNKNOWN }

data class GeometryResult(
    val type: ComicType?,
    val count: Int,
    val confidence: GeometryConfidence = if (type == null) GeometryConfidence.UNKNOWN else GeometryConfidence.CLEAR,
)

object ComicGeometry {
    const val VERSION = 1

    /** Previous evidence must belong to this content generation and classifier version. */
    fun update(total: Int, pages: List<BodyPage>, previous: GeometryResult?): GeometryResult {
        return updateRetained(total, ComicSamples.retain(total, pages), previous)
    }

    internal fun updateRetained(total: Int, body: List<BodyPage>, previous: GeometryResult?): GeometryResult {
        val next = evaluate(total, body)
        if (previous?.type == null || next.type == previous.type) return next
        if (next.count < 4 || next.count < previous.count) return previous
        val contrary = body.filter {
            if (previous.type == ComicType.STRIP) it.band <= AspectBand.PORTRAIT else it.band >= AspectBand.STRONG
        }
        val enough = if (next.count == previous.count) contrary.size * 4 >= next.count * 3 else contrary.size * 2 > next.count
        return if (enough && distributed(total, contrary.first().index, contrary.last().index)) next else previous
    }

    fun classify(total: Int, pages: List<BodyPage>): GeometryResult = evaluate(total, ComicSamples.retain(total, pages))

    private fun evaluate(total: Int, body: List<BodyPage>): GeometryResult {
        var first = -1
        var last = -1
        var tall = 0
        for (page in body) {
            if (page.band < AspectBand.STRONG) continue
            if (tall++ == 0) first = page.index
            last = page.index
        }
        // A strict majority also guarantees a strong median. Require another vote on conflict.
        val strip = tall * 4 >= body.size * 3
        val type = when {
            total == 1 && body.firstOrNull()?.band == AspectBand.LONG -> ComicType.STRIP
            strip && distributed(total, first, last) -> ComicType.STRIP
            tall == 0 && paginated(total, body) -> ComicType.ORDINARY
            else -> null
        }
        val confidence = when {
            type != null -> GeometryConfidence.CLEAR
            body.isEmpty() -> GeometryConfidence.UNKNOWN
            tall == body.size -> GeometryConfidence.LIKELY
            else -> GeometryConfidence.AMBIGUOUS
        }
        return GeometryResult(type, body.size, confidence)
    }

    // Retained slots are ordered. Empty or single-vote spans have zero distance.
    private fun distributed(total: Int, first: Int, last: Int): Boolean {
        val beyondIntro = total <= 6 || last >= maxOf(5, total / 4)
        return beyondIntro && last - first >= maxOf(1, total / 8)
    }

    private fun paginated(total: Int, body: List<BodyPage>): Boolean {
        var first = -1
        var last = -1
        var portrait = -1
        for (page in body) {
            val band = page.band
            if (band > AspectBand.PORTRAIT) return false
            if (band == AspectBand.LANDSCAPE) {
                if (first < 0) first = page.index
                last = page.index
            } else if (first >= 0 && portrait < 0) {
                portrait = page.index
            }
        }
        return portrait in 0 until last && distributed(total, first, last)
    }
}
