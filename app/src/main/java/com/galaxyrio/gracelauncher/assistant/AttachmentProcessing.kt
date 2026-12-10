package com.galaxyrio.gracelauncher.assistant

import android.content.Context
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Fixed app-owned notices only; never exception text from a provider, parser, or OCR engine. */
internal class AttachmentProcessingException(val notice: String) : Exception()

private fun pdfNarrowerInputAdvice(totalPages: Int, range: PdfPageRange): String = when {
    range.first != range.last -> "Choose a smaller page range or use a smaller text document."
    totalPages == 1 -> "This one-page PDF cannot be narrowed. Use a smaller text document or another PDF."
    else -> "This page cannot be narrowed further. Choose another page or use a smaller text document."
}

/** Takes staged ownership via [release]. No reads, parsing, or inference until explicit submit. */
internal fun attachmentAnswerInput(
    context: Context,
    staged: StagedAttachment,
    displayName: String,
    selected: PdfPageRange? = null,
    release: () -> Unit,
): AttachmentAnswerInput = AttachmentAnswerInput(
    displayName = displayName,
    requiresVision = staged.kind in setOf(AttachmentKind.JPEG, AttachmentKind.PNG, AttachmentKind.WEBP),
    release = release,
    pdfRange = selected,
    isPdf = staged.kind == AttachmentKind.PDF,
    prepare = {
        var owned: PreparedAttachmentAnswer? = null
        try {
            withContext(Dispatchers.IO) {
                owned = when (staged.kind) {
                    AttachmentKind.PDF -> ParcelFileDescriptor.open(staged.file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                        PreparedAttachmentAnswer(pdf = preparePdf(context, it, selected, PDF_ATTACHMENT_TEXT_TOKEN_BUDGET))
                    }
                    AttachmentKind.JPEG, AttachmentKind.PNG, AttachmentKind.WEBP -> {
                        if (staged.file.length() !in 1..AssistantImagePreparation.MAX_ENCODED_BYTES.toLong())
                            throw AttachmentProcessingException("Image is too large. Choose a smaller image. Attachment and question kept.")
                        val encoded = staged.file.readBytes()
                        try { PreparedAttachmentAnswer(imageTga = AssistantImagePreparation.encodedImageToTga(encoded)) }
                        finally { encoded.fill(0) }
                    }
                    else -> AttachmentDocumentText.prepare(staged.file, staged.kind).let {
                        PreparedAttachmentAnswer(text = it.text, scopeNotice = it.scopeNotice)
                    }
                }
                currentCoroutineContext().ensureActive()
            }
            currentCoroutineContext().ensureActive()
            requireNotNull(owned)
        } catch (e: Throwable) {
            owned?.close()
            throw e
        }
    },
)

internal const val PDF_ATTACHMENT_TEXT_TOKEN_BUDGET = 1800

/** Reuse only a fully validated transcript for this live staged input, range, model and chat revision. */
internal suspend fun prepareAttachmentAnswer(
    input: AttachmentAnswerInput,
    model: AssistantModel,
    revision: Long,
    cache: PreparedPdfAnswerCache,
    isCurrent: () -> Boolean,
): PreparedAttachmentAnswer {
    if (!input.isPdf) return input.prepare()
    cache.get(input, model, revision)?.let { return it }

    val raw = input.prepare()
    val preparation = raw.pdf ?: run {
        raw.close()
        throw AttachmentProcessingException("PDF could not be prepared locally. No answer generated. Attachment and question kept.")
    }
    val prepared = try { preparePdfAnswer(preparation) } finally { raw.close() }
    try {
        input.pdfRange?.let { selected ->
            if (prepared.coverage?.selected != selected)
                throw AttachmentProcessingException("Selected PDF range changed. No answer generated. Select the range again.")
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw CancellationException("Stale attachment preparation")
        cache.put(input, model, revision, prepared)
        return prepared
    } catch (e: Throwable) {
        prepared.close()
        throw e
    }
}

/** Builds the only PDF transcript accepted by attachment answer/summary inference. */
internal suspend fun preparePdfAnswer(preparation: PdfPreparation): PreparedAttachmentAnswer {
    if (preparation is PdfPreparation.Failed) {
        val next = when (preparation.problem) {
            PdfProblem.ANDROID_15_REQUIRED -> "PDF requires Android 15 or later. Choose an image or text document instead."
            PdfProblem.RANGE_REQUIRED, PdfProblem.INVALID_RANGE -> "Select a valid range of up to five pages" +
                (preparation.totalPages?.let { " of $it" } ?: "") + "."
            PdfProblem.TEXT_BUDGET -> {
                val range = preparation.selected
                val total = preparation.totalPages
                val advice = if (range != null && total != null) pdfNarrowerInputAdvice(total, range)
                    else "Use a smaller text document or another PDF."
                "PDF exceeds the local evidence budget. $advice"
            }
            PdfProblem.LOCKED -> "Encrypted PDFs are unsupported. Choose an unencrypted document."
            PdfProblem.OCR_UNAVAILABLE -> "Bundled PDF OCR is unavailable. Retry with another PDF."
            else -> "PDF could not be prepared locally. Retry with a smaller range or another document."
        }
        throw AttachmentProcessingException("$next No answer generated. Attachment and question kept.")
    }
    preparation as PdfPreparation.Ready
    val range = preparation.selected
    if (preparation.totalPages !in 1..PDF_MAX_PAGES || range.first < 1 || range.last > preparation.totalPages ||
        range.last < range.first || range.last.toLong() - range.first + 1 > PDF_MAX_SELECTED_PAGES ||
        preparation.pages.map { it.number } != (range.first..range.last).toList()) {
        throw AttachmentProcessingException("Invalid PDF page coverage. No answer generated. Select a range of up to five pages again.")
    }

    val pageText = mutableListOf<Pair<Int, String>>()
    val noText = mutableListOf<Int>()
    val failed = mutableListOf<Int>()
    val overLimit = mutableListOf<Int>()
    for (page in preparation.pages) {
        currentCoroutineContext().ensureActive()
        when (page) {
            is PdfPageData.OcrText -> when {
                page.text.isBlank() -> noText += page.number
                page.text.length > PDF_MAX_PAGE_TEXT_CHARS -> overLimit += page.number
                !validPdfRasterSize(page.size) -> failed += page.number
                else -> pageText += page.number to page.text
            }
            is PdfPageData.NoTextRecognized -> noText += page.number
            is PdfPageData.OcrFailed -> failed += page.number
            is PdfPageData.OcrOverLimit -> overLimit += page.number
            is PdfPageData.Raster -> failed += page.number
        }
    }
    val failedPages = (noText + failed + overLimit).sorted()
    if (failedPages.isNotEmpty()) {
        val reasons = buildList {
            if (noText.isNotEmpty()) add("No text recognized on pages ${noText.joinToString(", ")}.")
            if (failed.isNotEmpty()) add("OCR failed on pages ${failed.joinToString(", ")}.")
            if (overLimit.isNotEmpty()) add("OCR output exceeded the per-page limit on pages ${overLimit.joinToString(", ")}.")
        }.joinToString(" ")
        val advice = if (overLimit.isNotEmpty()) "Choose a smaller page range or another PDF."
            else pdfNarrowerInputAdvice(preparation.totalPages, range)
        throw AttachmentProcessingException("Selected pages: ${range.first}–${range.last} of ${preparation.totalPages}. " +
            "Failed pages: ${failedPages.joinToString(", ")}. $reasons No answer generated; no pages reported as used. $advice Attachment and question kept.")
    }

    val text = pageText.joinToString("\n\n") { (number, value) -> "Page $number:\n$value" }
    if (estimateTokens(text) > PDF_ATTACHMENT_TEXT_TOKEN_BUDGET) throw AttachmentProcessingException(
        "Selected pages: ${range.first}–${range.last} of ${preparation.totalPages} exceed the local evidence budget including page labels. " +
            "No answer generated. ${pdfNarrowerInputAdvice(preparation.totalPages, range)} Attachment and question kept.")
    return PreparedAttachmentAnswer(
        text = text,
        coverage = AttachmentAnswerCoverage(preparation.totalPages, pageText.map { it.first }, emptyList(), range,
            extracted = pageText.map { it.first }),
        pages = pageText.map { PreparedAttachmentPage(it.first, it.second) },
    )
}
