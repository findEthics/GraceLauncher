package com.galaxyrio.gracelauncher.assistant.eval

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.assistant.AttachmentKind
import com.galaxyrio.gracelauncher.assistant.PdfPageData
import com.galaxyrio.gracelauncher.assistant.PdfPageRange
import com.galaxyrio.gracelauncher.assistant.PdfPreparation
import com.galaxyrio.gracelauncher.assistant.StagedAttachment
import com.galaxyrio.gracelauncher.assistant.attachmentAnswerInput
import com.galaxyrio.gracelauncher.assistant.inspectPdfPageCount
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in capture (`-e harnessCapture true`): runs the app's own PDF preparation (isolated worker + OCR) over every `*.pdf` in
 * `<files>/<-e captureDir>/in/` and writes `<name>.json` ({name, total_pages, pages, failed_pages}) to `.../out/`. The host
 * runner reads those page texts as its PDF input, so host and device see identical text. One page per preparation call, through
 * the production [attachmentAnswerInput] (so `isPdf` and `pdfRange` are set exactly as in the app).
 */
class PdfCaptureTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val context get() = instrumentation.targetContext

    @Test fun capture() {
        assumeTrue("Opt-in PDF capture", args.getString("harnessCapture") == "true")
        val base = File(requireNotNull(context.getExternalFilesDir(null)), requireNotNull(args.getString("captureDir")) { "captureDir is required" })
        val out = File(base, "out").apply { deleteRecursively(); mkdirs() }
        val pdfs = File(base, "in").listFiles { f -> f.extension == "pdf" }.orEmpty().sortedBy { it.name }
        assertTrue("No PDFs in ${File(base, "in")}", pdfs.isNotEmpty())
        for (pdf in pdfs) {
            val total = runBlocking { ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { inspectPdfPageCount(context, it) } }
                ?: error("Cannot read page count of ${pdf.name}")
            val pages = JSONArray()
            val failed = JSONArray()
            for (page in 1..total) {
                val copy = File.createTempFile("capture-", ".bin", context.cacheDir).also { pdf.copyTo(it, overwrite = true) }
                val staged = StagedAttachment(AttachmentKind.PDF, copy.length(), copy, pdf.name)
                val input = attachmentAnswerInput(context, staged, pdf.name, PdfPageRange(page, page), release = { copy.delete() })
                val prepared = try { runBlocking { input.prepare() } } finally { input.release() }
                val text = ((prepared.pdf as? PdfPreparation.Ready)?.pages?.singleOrNull() as? PdfPageData.OcrText)?.text
                pages.put(text.orEmpty())
                if (text == null) failed.put(page)
                prepared.close()
            }
            File(out, "${pdf.nameWithoutExtension}.json").writeText(
                JSONObject().put("name", pdf.name).put("total_pages", total).put("pages", pages).put("failed_pages", failed).toString(2))
        }
    }
}
