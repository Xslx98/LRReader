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
        return if (enough && distributed(total, contrary)) next else previous
    }

    fun classify(total: Int, pages: List<BodyPage>): GeometryResult = evaluate(total, ComicSamples.retain(total, pages))

    private fun evaluate(total: Int, body: List<BodyPage>): GeometryResult {
        val tall = body.filter { it.band >= AspectBand.STRONG }
        // A strict majority also guarantees a strong median. Require another vote on conflict.
        val strip = tall.size * 4 >= body.size * 3
        val type = when {
            total == 1 && body.firstOrNull()?.band == AspectBand.LONG -> ComicType.STRIP
            strip && distributed(total, tall) -> ComicType.STRIP
            tall.isEmpty() && paginated(total, body) -> ComicType.ORDINARY
            else -> null
        }
        val confidence = when {
            type != null -> GeometryConfidence.CLEAR
            body.isEmpty() -> GeometryConfidence.UNKNOWN
            tall.isNotEmpty() && tall.size == body.size -> GeometryConfidence.LIKELY
            else -> GeometryConfidence.AMBIGUOUS
        }
        return GeometryResult(type, body.size, confidence)
    }

    // Retained slots are in ascending page order. Filtering preserves that order.
    private fun distributed(total: Int, pages: List<BodyPage>): Boolean {
        if (pages.size < 2) return false
        val last = pages.last().index
        val beyondIntro = total <= 6 || last >= maxOf(5, total / 4)
        return beyondIntro && last - pages.first().index >= maxOf(1, total / 8)
    }

    private fun paginated(total: Int, body: List<BodyPage>): Boolean {
        val spreads = body.filter { it.band == AspectBand.LANDSCAPE }
        if (!distributed(total, spreads) || body.any { it.band > AspectBand.PORTRAIT }) return false
        val first = spreads.first().index
        val last = spreads.last().index
        return body.any { it.index in first..last && it.band == AspectBand.PORTRAIT }
    }
}
