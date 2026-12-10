package com.galaxyrio.gracelauncher.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Compile now; run only on a separately authorized API-appropriate target. */
class PdfPreparationPlatformTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withPdf(block: (File) -> Unit) = withPdf(::writePreflightPdf, block)

    private fun withPdf(draw: (PdfDocument) -> Unit, block: (File) -> Unit) {
        val file = File.createTempFile("pdf-platform-", ".pdf", context.cacheDir)
        try {
            val doc = PdfDocument()
            try {
                draw(doc)
                file.outputStream().use(doc::writeTo)
            } finally { doc.close() }
            block(file)
        } finally { file.delete() }
    }

    private fun writePreflightPdf(doc: PdfDocument) {
        drawPage(doc, 1) { canvas ->
            canvas.drawText("PDF-TEXT-P1", 20f, 40f, Paint().apply { textSize = 18f })
        }
        drawPage(doc, 2) { canvas ->
            val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try { canvas.drawBitmap(bitmap, 0f, 0f, null) } finally { bitmap.recycle() }
        }
    }

    private fun drawPage(doc: PdfDocument, number: Int, draw: (Canvas) -> Unit) {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, number).create())
        try { draw(page.canvas) } finally { doc.finishPage(page) }
    }

    private fun writeOcrFixturePdf(doc: PdfDocument) {
        val digitalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 40f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        drawPage(doc, 1) { canvas ->
            canvas.drawText("BORN DIGITAL", 48f, 110f, digitalPaint)
            canvas.drawText("ORCHID 42718", 48f, 180f, digitalPaint)
        }
        drawPage(doc, 2) { canvas ->
            canvas.drawText("HYBRID VECTOR 5824", 48f, 78f, digitalPaint)
            val scan = printedScan(listOf("RASTER ANCHOR 90472"), 1224, 240, 60f)
            try { canvas.drawBitmap(scan, null, RectF(32f, 112f, 580f, 246f), null) }
            finally { scan.recycle() }
        }
        drawPage(doc, 3) { /* A blank page must stay a typed no-text result. */ }
        drawPage(doc, 4) { canvas ->
            val scan = printedScan(listOf("SCAN ID 731942", "TOTAL 482.75"), 1224, 1584, 104f)
            try { canvas.drawBitmap(scan, null, RectF(0f, 0f, 612f, 792f), null) }
            finally { scan.recycle() }
        }
    }

    private fun printedScan(lines: List<String>, width: Int, height: Int, textSize: Float): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                this.textSize = textSize
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            lines.forEachIndexed { index, text ->
                canvas.drawText(text, 72f, 220f + index * (textSize * 1.8f), paint)
            }
        }

    private fun assertOcrContains(text: String, anchor: String) {
        val normalized = text.uppercase().filter { it.isLetterOrDigit() }
        val expected = anchor.uppercase().filter { it.isLetterOrDigit() }
        assertTrue("OCR missed '$anchor': $text", normalized.contains(expected))
    }

    @Test fun countOnlyPreflightAvoidsOcrAndUnsupportedSdkFailsBeforeModelOpen() = withPdf { file ->
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            if (Build.VERSION.SDK_INT < 35) {
                assertEquals(PdfPreparation.Failed(PdfProblem.ANDROID_15_REQUIRED),
                    runBlocking { preparePdf(context, fd, null, 1000) })
            } else {
                // This whole-document count probe must not open or invoke the OCR model.
                assertEquals(2, runBlocking { inspectPdfPageCount(context, fd) })
                assertTrue(File(context.noBackupFilesDir, "pdf-preparation").listFiles().orEmpty().isEmpty())
            }
        }
    }

    @Test fun descriptorMustBeReadOnlyAndCorruptInputFailsWithoutLeakingPlatformException() = withPdf { file ->
        if (Build.VERSION.SDK_INT >= 35) {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
                assertEquals(PdfPreparation.Failed(PdfProblem.SOURCE_LIMIT), runBlocking { preparePdf(context, fd, null, 1000) })
            }
            file.writeText("not a PDF")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                assertEquals(null, runBlocking { inspectPdfPageCount(context, fd) })
            }
        }
    }

    @Test fun preparePdfUsesBundledOcrForDigitalHybridBlankAndPrintedNumericPages() {
        org.junit.Assume.assumeTrue("PDF OCR requires Android 15", Build.VERSION.SDK_INT >= 35)
        withPdf(::writeOcrFixturePdf) { file ->
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                val result = runBlocking { preparePdf(context, fd, null, PDF_ATTACHMENT_TEXT_TOKEN_BUDGET) }
                val ready = result as? PdfPreparation.Ready
                    ?: throw AssertionError("Expected OCR preparation, got $result")

                assertEquals(4, ready.totalPages)
                assertEquals(PdfPageRange(1, 4), ready.selected)
                assertEquals(listOf(1, 2, 4), ready.preparedPages)
                assertEquals(listOf(3), ready.failedPages)
                assertOcrContains((ready.pages[0] as PdfPageData.OcrText).text, "BORN DIGITAL")
                assertOcrContains((ready.pages[0] as PdfPageData.OcrText).text, "ORCHID 42718")
                assertOcrContains((ready.pages[1] as PdfPageData.OcrText).text, "HYBRID VECTOR 5824")
                assertOcrContains((ready.pages[1] as PdfPageData.OcrText).text, "RASTER ANCHOR 90472")
                assertTrue("Blank page was not classified as no text: ${ready.pages[2]}",
                    ready.pages[2] is PdfPageData.NoTextRecognized)
                assertOcrContains((ready.pages[3] as PdfPageData.OcrText).text, "731942")
            }
        }
    }
}
