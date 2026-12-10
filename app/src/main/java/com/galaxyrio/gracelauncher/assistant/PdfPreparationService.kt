package com.galaxyrio.gracelauncher.assistant

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Binder
import android.os.BadParcelableException
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal const val PDF_WORKER_INTERFACE = "com.galaxyrio.gracelauncher.PdfPreparation"
internal const val PDF_WORKER_PREPARE = IBinder.FIRST_CALL_TRANSACTION
internal const val PDF_WORKER_DONE = IBinder.FIRST_CALL_TRANSACTION

internal fun validPdfDescriptor(fd: ParcelFileDescriptor): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    return try {
        val stat = Os.fstat(fd.fileDescriptor)
        OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 1..PDF_MAX_SOURCE_BYTES &&
            (Os.fcntlInt(fd.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE) == OsConstants.O_RDONLY
    } catch (_: Exception) { false }
}

internal fun validPdfOcrDescriptor(fd: ParcelFileDescriptor, offset: Long, length: Long): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    return try {
        val stat = Os.fstat(fd.fileDescriptor)
        OsConstants.S_ISREG(stat.st_mode) &&
            (Os.fcntlInt(fd.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE) == OsConstants.O_RDONLY &&
            validPdfOcrModelSlice(offset, length, stat.st_size)
    } catch (_: Exception) { false }
}

/** Only validated read-only descriptors, asset slices, bounded scalars, and a callback cross Binder. */
class PdfPreparationService : Service() {
    private val started = AtomicBoolean()
    private val executor = Executors.newSingleThreadExecutor()
    private val deadline = Handler(Looper.getMainLooper())
    private val terminate = Runnable { Process.killProcess(Process.myPid()) }

    override fun onCreate() {
        super.onCreate()
        deadline.postDelayed(terminate, PDF_DEADLINE_MS)
    }

    override fun onBind(intent: Intent?): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PDF_WORKER_PREPARE) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(PDF_WORKER_INTERFACE)
            // Source/result/model descriptors, bounded slices/scalars and callback only.
            if (data.dataSize() > 1024 || !started.compareAndSet(false, true)) return true
            var input: ParcelFileDescriptor? = null
            var output: ParcelFileDescriptor? = null
            var model: ParcelFileDescriptor? = null
            try {
                input = data.readFileDescriptor() ?: throw IOException()
                output = data.readFileDescriptor() ?: throw IOException()
                val hasModel = data.readInt()
                if (hasModel !in 0..1) throw BadParcelableException("Invalid PDF model flag")
                val modelOffset: Long
                val modelLength: Long
                if (hasModel == 1) {
                    model = data.readFileDescriptor() ?: throw IOException()
                    modelOffset = data.readLong()
                    modelLength = data.readLong()
                } else {
                    modelOffset = 0
                    modelLength = 0
                }
                val rangeFlag = data.readInt()
                if (rangeFlag !in 0..1) throw BadParcelableException("Invalid PDF range flag")
                val hasRange = rangeFlag == 1
                val first = data.readInt()
                val last = data.readInt()
                val budget = data.readInt()
                val callback = data.readStrongBinder() ?: throw IOException()
                if (data.dataAvail() != 0) throw BadParcelableException("Unexpected trailing PDF worker data")
                val source = input
                val sink = output
                val modelSource = model
                executor.execute {
                    try {
                        val result = when {
                            Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                                PdfPreparation.Failed(PdfProblem.ANDROID_15_REQUIRED)
                            !validPdfDescriptor(source) -> PdfPreparation.Failed(PdfProblem.SOURCE_LIMIT)
                            else -> renderPdf(source, modelSource, modelOffset, modelLength,
                                if (hasRange) PdfPageRange(first, last) else null, budget)
                        }
                        ParcelFileDescriptor.AutoCloseOutputStream(sink).use { writePdfPreparation(it, result) }
                        val done = Parcel.obtain()
                        try {
                            done.writeInterfaceToken(PDF_WORKER_INTERFACE)
                            callback.transact(PDF_WORKER_DONE, done, null, IBinder.FLAG_ONEWAY)
                        } finally { done.recycle() }
                    } catch (_: Exception) {
                        // A disconnected client must never keep native parsing alive.
                        deadline.post(terminate)
                    } finally {
                        runCatching { source.close() }
                        runCatching { sink.close() }
                        runCatching { modelSource?.close() }
                    }
                }
                input = null
                output = null
                model = null
            } catch (_: Exception) {
                deadline.post(terminate)
            } finally {
                runCatching { input?.close() }
                runCatching { output?.close() }
                runCatching { model?.close() }
            }
            return true
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // Interrupting a thread cannot stop native PdfRenderer. Kill this isolated worker instead.
        terminate.run()
        return false
    }

    override fun onDestroy() {
        executor.shutdownNow()
        terminate.run()
        super.onDestroy()
    }
}

@RequiresApi(35)
private fun renderPdf(
    input: ParcelFileDescriptor,
    model: ParcelFileDescriptor?,
    modelOffset: Long,
    modelLength: Long,
    range: PdfPageRange?,
    budget: Int,
): PdfPreparation = try {
    val encrypted = ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(input.fileDescriptor)).buffered().use(::pdfHasEncryptionMarker)
    Os.lseek(input.fileDescriptor, 0, OsConstants.SEEK_SET)
    if (encrypted) PdfPreparation.Failed(PdfProblem.LOCKED) else PdfRenderer(input).use { renderer ->
        val count = renderer.pageCount
        pdfPageSelectionFailure(count, range)?.let { return@use it }
        val selected = range ?: PdfPageRange(1, count)
        if (budget !in 1..PDF_MAX_TEXT_TOKEN_BUDGET) return@use PdfPreparation.Failed(PdfProblem.TEXT_BUDGET, count, selected)
        val modelFile = model ?: return@use PdfPreparation.Failed(PdfProblem.OCR_UNAVAILABLE, count, selected)
        if (!validPdfOcrDescriptor(modelFile, modelOffset, modelLength))
            return@use PdfPreparation.Failed(PdfProblem.OCR_UNAVAILABLE, count, selected)

        try {
            BundledPdfOcr(modelFile, modelOffset, modelLength).use { ocr ->
                preparePdfPages(object : PdfDocumentSource {
                    override val pageCount get() = count
                    override fun page(number: Int): PdfSourcePage {
                        val page = renderer.openPage(number - 1)
                        return object : PdfSourcePage {
                            override val width get() = page.width
                            override val height get() = page.height
                            override fun recognize(size: PdfRasterSize): String {
                                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                                try {
                                    bitmap.eraseColor(Color.WHITE)
                                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    return ocr.recognize(bitmap)
                                } finally { bitmap.recycle() }
                            }
                            override fun close() = page.close()
                        }
                    }
                }, range, budget)
            }
        } catch (_: Exception) {
            PdfPreparation.Failed(PdfProblem.OCR_UNAVAILABLE, count, selected)
        }
    }
} catch (_: SecurityException) {
    PdfPreparation.Failed(PdfProblem.LOCKED)
} catch (_: Exception) {
    PdfPreparation.Failed(PdfProblem.CORRUPT)
}
