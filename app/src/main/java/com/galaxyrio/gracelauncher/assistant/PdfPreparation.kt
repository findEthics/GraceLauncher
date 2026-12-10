package com.galaxyrio.gracelauncher.assistant

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

internal const val PDF_MAX_SOURCE_BYTES = 20L * 1024 * 1024
internal const val PDF_MAX_PAGES = 500
internal const val PDF_MAX_SELECTED_PAGES = 5
internal const val PDF_MAX_PAGE_TEXT_CHARS = 32_768
internal const val PDF_MAX_PAGE_PIXELS = 3_000_000L
internal const val PDF_MAX_RASTER_EDGE = 1_684
internal const val PDF_MAX_OCR_MODEL_BYTES = 256L * 1024 * 1024
internal const val PDF_MAX_TEXT_TOKEN_BUDGET = 65_536
internal const val PDF_DEADLINE_MS = 15_000L

/** Conservative preflight: even markers in comments/streams are rejected, never unlocked. */
internal fun pdfHasEncryptionMarker(input: InputStream): Boolean {
    val marker = Regex("/(?:E|#45)(?:n|#6[eE])(?:c|#63)(?:r|#72)(?:y|#79)(?:p|#70)(?:t|#74)")
    val buffer = ByteArray(8192)
    var tail = ""
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return false
        total += count
        if (total > PDF_MAX_SOURCE_BYTES) throw IOException("PDF source limit")
        val text = tail + String(buffer, 0, count, Charsets.ISO_8859_1)
        if (marker.containsMatchIn(text)) return true
        tail = text.takeLast(32)
    }
}

fun pdfPlatformAvailable(sdk: Int) = sdk >= 35

/** One-based, inclusive. Validation requires the actual document page count. */
data class PdfPageRange(val first: Int, val last: Int)
data class PdfRasterSize(val width: Int, val height: Int)

enum class PdfProblem {
    ANDROID_15_REQUIRED, SOURCE_LIMIT, PAGE_LIMIT, RANGE_REQUIRED, INVALID_RANGE,
    LOCKED, CORRUPT, TEXT_BUDGET, OCR_UNAVAILABLE, WORKER_UNAVAILABLE, DEADLINE
}

sealed interface PdfPageData {
    val number: Int
    data class OcrText(override val number: Int, val size: PdfRasterSize, val text: String) : PdfPageData
    data class NoTextRecognized(override val number: Int, val size: PdfRasterSize) : PdfPageData
    data class OcrFailed(override val number: Int, val size: PdfRasterSize? = null) : PdfPageData
    data class OcrOverLimit(override val number: Int, val size: PdfRasterSize) : PdfPageData
    /** Kept only for the existing answer cleanup owner; production OCR never sends page pixels. */
    data class Raster(override val number: Int, val size: PdfRasterSize, val png: ByteArray) : PdfPageData
}

sealed interface PdfPreparation {
    data class Failed(val problem: PdfProblem, val totalPages: Int? = null, val selected: PdfPageRange? = null) : PdfPreparation
    /** Includes an entry for every selected page, including failures; never means "answered". */
    data class Ready(val totalPages: Int, val selected: PdfPageRange, val pages: List<PdfPageData>) : PdfPreparation {
        val preparedPages get() = pages.filterIsInstance<PdfPageData.OcrText>().map { it.number }
        val failedPages get() = pages.filterNot { it is PdfPageData.OcrText }.map { it.number }
    }
}

internal interface PdfDocumentSource {
    val pageCount: Int
    fun page(number: Int): PdfSourcePage
}

internal interface PdfSourcePage : Closeable {
    val width: Int
    val height: Int
    fun recognize(size: PdfRasterSize): String
}

internal fun validPdfOcrModelSlice(offset: Long, length: Long, fileLength: Long): Boolean =
    offset >= 0 && fileLength >= 0 && length in 1..PDF_MAX_OCR_MODEL_BYTES &&
        offset <= fileLength && length <= fileLength - offset

internal fun validPdfRasterSize(size: PdfRasterSize): Boolean =
    size.width in 1..PDF_MAX_RASTER_EDGE && size.height in 1..PDF_MAX_RASTER_EDGE &&
        size.width.toLong() * size.height <= PDF_MAX_PAGE_PIXELS

internal fun pdfPageSelectionFailure(pageCount: Int, range: PdfPageRange?): PdfPreparation.Failed? {
    if (pageCount !in 1..PDF_MAX_PAGES) return PdfPreparation.Failed(PdfProblem.PAGE_LIMIT, pageCount, range)
    val selected = range ?: if (pageCount <= PDF_MAX_SELECTED_PAGES) PdfPageRange(1, pageCount)
        else return PdfPreparation.Failed(PdfProblem.RANGE_REQUIRED, pageCount)
    if (selected.first < 1 || selected.last < selected.first || selected.last > pageCount ||
        selected.last.toLong() - selected.first + 1 > PDF_MAX_SELECTED_PAGES) {
        return PdfPreparation.Failed(PdfProblem.INVALID_RANGE, pageCount, selected)
    }
    return null
}

internal fun pdfRasterSize(width: Int, height: Int): PdfRasterSize {
    if (width <= 0 || height <= 0) throw IOException("Invalid page dimensions")
    val scale = min(1.0, min(PDF_MAX_RASTER_EDGE.toDouble() / maxOf(width, height), sqrt(PDF_MAX_PAGE_PIXELS.toDouble() / width / height)))
    return PdfRasterSize(maxOf(1, floor(width * scale).toInt()), maxOf(1, floor(height * scale).toInt()))
}

internal fun preparePdfPages(doc: PdfDocumentSource, range: PdfPageRange?, textTokenBudget: Int): PdfPreparation {
    val count = doc.pageCount
    pdfPageSelectionFailure(count, range)?.let { return it }
    val selected = range ?: PdfPageRange(1, count)
    if (textTokenBudget <= 0) return PdfPreparation.Failed(PdfProblem.TEXT_BUDGET, count, selected)
    var tokens = 0L
    val pages = (selected.first..selected.last).map { number ->
        var size: PdfRasterSize? = null
        try {
            doc.page(number).use { page ->
                size = pdfRasterSize(page.width, page.height)
                val text = page.recognize(checkNotNull(size))
                when {
                    text.length > PDF_MAX_PAGE_TEXT_CHARS -> PdfPageData.OcrOverLimit(number, checkNotNull(size))
                    text.isBlank() -> PdfPageData.NoTextRecognized(number, checkNotNull(size))
                    else -> {
                        tokens += estimateTokens(text)
                        PdfPageData.OcrText(number, checkNotNull(size), text)
                    }
                }
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: BundledPdfOcrOutputLimitException) {
            size?.let { PdfPageData.OcrOverLimit(number, it) } ?: PdfPageData.OcrFailed(number)
        } catch (_: Exception) {
            PdfPageData.OcrFailed(number, size)
        }
    }
    if (tokens > textTokenBudget) return PdfPreparation.Failed(PdfProblem.TEXT_BUDGET, count, selected)
    return PdfPreparation.Ready(count, selected, pages)
}
