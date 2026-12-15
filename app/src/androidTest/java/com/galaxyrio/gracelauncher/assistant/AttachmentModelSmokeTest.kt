package com.galaxyrio.gracelauncher.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Direct instrumentation selector: `-e class com.galaxyrio.gracelauncher.assistant.AttachmentModelSmokeTest#scannedPdfAnswerUsesBundledOcrAndReportsPageOne -e attachmentModelSmoke true`. */
class AttachmentModelSmokeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val context get() = instrumentation.targetContext

    @Test
    fun scannedPdfAnswerUsesBundledOcrAndReportsPageOne() = runBlocking {
        assumeTrue("Opt-in live local-model inference", args.getString("attachmentModelSmoke") == "true")
        val modelName = args.getString("model") ?: "Gemma4E4B"
        val model = AssistantModel.valueOf(modelName)
        assertEquals("Dedicated model-matrix AVD required", "grace-model-matrix-api36", shell("getprop ro.boot.qemu.avd_name").trim())
        assertTrue("Scanned-PDF preparation requires Android 15+", Build.VERSION.SDK_INT >= 35)
        assertFalse("This smoke must use the production CPU backend", AssistantController.hasHardwareGpu(
            Build.HARDWARE, Build.FINGERPRINT, Build.MODEL,
        ))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = AssistantController(context, scope)
        var scanFile: File? = null
        try {
            assertTrue("Assistant must already be enabled; the smoke does not change settings", controller.enabled)
            assertEquals("$model must already be selected; the smoke never switches models",
                model, controller.selected)
            assertTrue("$model must already be ready; the smoke never downloads a model",
                controller.ready(model))

            val pdf = File.createTempFile("attachment-model-smoke-", ".pdf", context.cacheDir)
            scanFile = pdf
            writeRasterPdf(pdf)
            val staged = StagedAttachment(AttachmentKind.PDF, pdf.length(), pdf, "scan-smoke.pdf")
            val productionInput = attachmentAnswerInput(context, staged, "scan-smoke.pdf", release = { pdf.delete() })
            val preparation = AtomicReference<PdfPreparation?>()
            val input = AttachmentAnswerInput(
                displayName = productionInput.displayName,
                requiresVision = productionInput.requiresVision,
                prepare = {
                    productionInput.prepare().also { preparation.set(it.pdf) }
                },
                release = productionInput.release,
                pdfRange = productionInput.pdfRange,
                isPdf = productionInput.isPdf,
            )

            var stagedAccepted = false
            instrumentation.runOnMainSync {
                stagedAccepted = controller.stageAttachment(input)
                if (stagedAccepted) {
                    assertTrue(controller.chat.attachmentLocalOnly)
                    assertEquals(ChatSource.NONE, controller.chat.source)
                    controller.chat.draft = QUESTION
                    controller.submit()
                }
            }
            assertTrue("The real Controller must accept the test-owned staged PDF", stagedAccepted)

            val finished = awaitCompletion(controller)
            assertEquals("The local attachment route must not report an app error", "", finished.status)
            val turn = requireNotNull(finished.turn) { "The real Controller did not create an attachment turn" }
            assertTrue("Attachment answer turn must complete", turn.complete)
            assertEquals(QUESTION, turn.request)
            assertTrue("Turn must be marked as attachment-originated", turn.attachmentOrigin)
            assertEquals(ChatSource.NONE, turn.source)

            val preparedPdf = preparation.get() as? PdfPreparation.Ready
            assertTrue("Generated PDF must be recognized as a one-page scanned document", preparedPdf != null)
            assertEquals(1, preparedPdf!!.totalPages)
            assertEquals(listOf(1), preparedPdf.pages.map { it.number })
            val recognized = preparedPdf.pages.single() as PdfPageData.OcrText
            assertTrue("The isolated OCR engine must recognize the synthetic token", recognized.text.contains(SCAN_TOKEN))

            val reply = turn.response
            assertTrue("E4B answer must contain the exact synthetic token", reply.contains(SCAN_TOKEN))
            assertTrue("E4B answer must contain the literal digits", reply.contains("739184"))
            val coverage = requireNotNull(turn.attachmentCoverage) { "App turn is missing PDF page coverage" }
            assertEquals(1, coverage.total)
            assertEquals(listOf(1), coverage.used)
            assertEquals(emptyList<Int>(), coverage.failed)
            assertEquals(PdfPageRange(1, 1), coverage.selected)
            assertTrue("App-rendered reply must report page 1 coverage", reply.contains("Pages supplied: 1 of 1."))
        } finally {
            try {
                instrumentation.runOnMainSync { controller.close() }
            } finally {
                scope.cancel()
                scanFile?.delete()
            }
        }
    }

    private suspend fun awaitCompletion(controller: AssistantController): Completion = withTimeout(240_000L) {
        while (true) {
            var snapshot: Completion? = null
            instrumentation.runOnMainSync {
                snapshot = Completion(controller.busy, controller.status, controller.chat.turns.lastOrNull())
            }
            val current = requireNotNull(snapshot)
            if (!current.busy) return@withTimeout current
            delay(200)
        }
        error("Unreachable")
    }

    private data class Completion(val busy: Boolean, val status: String, val turn: ChatTurn?)

    private fun writeRasterPdf(file: File) {
        val width = 1200
        val height = 800
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val document = PdfDocument()
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas = Canvas(bitmap)
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 56f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            canvas.drawText("VERIFICATION TOKEN", width / 2f, 270f, label)
            val code = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 128f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            canvas.drawText(SCAN_TOKEN, width / 2f, 520f, code)

            val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, 1).create())
            page.canvas.drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            document.finishPage(page)
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
            bitmap.recycle()
        }
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }

    private companion object {
        const val SCAN_TOKEN = "ZEBRA-739184"
        const val QUESTION = "What exact verification token is printed on the scanned page? Reply with the token verbatim, including punctuation, and nothing else."
    }
}
