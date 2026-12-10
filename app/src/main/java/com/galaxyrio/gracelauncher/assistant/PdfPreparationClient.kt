package com.galaxyrio.gracelauncher.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.AssetFileDescriptor
import android.os.Binder
import android.os.BadParcelableException
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.system.Os
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Prepares the selected pages in the isolated worker; the caller retains source ownership. */
suspend fun preparePdf(
    context: Context,
    descriptor: ParcelFileDescriptor,
    selected: PdfPageRange?,
    textTokenBudget: Int,
): PdfPreparation = runPdfWorker(context, descriptor, selected, textTokenBudget, withOcrModel = true)

/** The page-count probe sends an invalid range intentionally, so the worker never opens the OCR model. */
internal suspend fun inspectPdfPageCount(context: Context, descriptor: ParcelFileDescriptor): Int? =
    (runPdfWorker(context, descriptor, PdfPageRange(0, 0), textTokenBudget = 1, withOcrModel = false)
        as? PdfPreparation.Failed)
        ?.takeIf { it.problem == PdfProblem.INVALID_RANGE }
        ?.totalPages

private suspend fun runPdfWorker(
    context: Context,
    descriptor: ParcelFileDescriptor,
    selected: PdfPageRange?,
    textTokenBudget: Int,
    withOcrModel: Boolean,
): PdfPreparation {
    if (!pdfPlatformAvailable(Build.VERSION.SDK_INT)) return PdfPreparation.Failed(PdfProblem.ANDROID_15_REQUIRED)
    return withTimeoutOrNull(PDF_DEADLINE_MS) {
        withContext(Dispatchers.IO) {
            if (!validPdfDescriptor(descriptor)) return@withContext PdfPreparation.Failed(PdfProblem.SOURCE_LIMIT)
            if (textTokenBudget !in 1..PDF_MAX_TEXT_TOKEN_BUDGET) return@withContext PdfPreparation.Failed(PdfProblem.TEXT_BUDGET)

            val app = context.applicationContext
            var modelAsset: AssetFileDescriptor? = null
            var modelSource: ParcelFileDescriptor? = null
            try {
                if (withOcrModel) {
                    modelAsset = try { openBundledPdfOcrModel(app) }
                    catch (_: Exception) { return@withContext PdfPreparation.Failed(PdfProblem.OCR_UNAVAILABLE) }
                    val asset = checkNotNull(modelAsset)
                    if (!validPdfOcrDescriptor(asset.parcelFileDescriptor, asset.startOffset, asset.length))
                        return@withContext PdfPreparation.Failed(PdfProblem.OCR_UNAVAILABLE)
                    modelSource = ParcelFileDescriptor.dup(asset.parcelFileDescriptor.fileDescriptor)
                }
                requestPdfWorker(app, descriptor, selected, textTokenBudget, modelSource,
                    modelAsset?.startOffset ?: 0L, modelAsset?.length ?: 0L)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PdfPreparation.Failed(if (withOcrModel) PdfProblem.OCR_UNAVAILABLE else PdfProblem.WORKER_UNAVAILABLE)
            } finally {
                runCatching { modelSource?.close() }
                runCatching { modelAsset?.close() }
            }
        }
    } ?: PdfPreparation.Failed(PdfProblem.DEADLINE)
}

private suspend fun requestPdfWorker(
    app: Context,
    descriptor: ParcelFileDescriptor,
    selected: PdfPageRange?,
    textTokenBudget: Int,
    model: ParcelFileDescriptor?,
    modelOffset: Long,
    modelLength: Long,
): PdfPreparation = withContext(Dispatchers.IO) {
    val completion = CompletableDeferred<Unit>()
    var bound = false
    var resultFile: File? = null
    var source: ParcelFileDescriptor? = null
    var sink: ParcelFileDescriptor? = null
    var result: ParcelFileDescriptor? = null
    val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PDF_WORKER_DONE) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(PDF_WORKER_INTERFACE)
            if (data.dataAvail() != 0) throw BadParcelableException("Unexpected trailing PDF worker data")
            completion.complete(Unit)
            return true
        }
    }
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val request = Parcel.obtain()
            try {
                request.writeInterfaceToken(PDF_WORKER_INTERFACE)
                request.writeFileDescriptor(checkNotNull(source).fileDescriptor)
                request.writeFileDescriptor(checkNotNull(sink).fileDescriptor)
                request.writeInt(if (model == null) 0 else 1)
                if (model != null) {
                    request.writeFileDescriptor(model.fileDescriptor)
                    request.writeLong(modelOffset)
                    request.writeLong(modelLength)
                }
                request.writeInt(if (selected == null) 0 else 1)
                request.writeInt(selected?.first ?: 0)
                request.writeInt(selected?.last ?: 0)
                request.writeInt(textTokenBudget)
                request.writeStrongBinder(callback)
                if (!service.transact(PDF_WORKER_PREPARE, request, null, IBinder.FLAG_ONEWAY)) error("Unavailable")
            } catch (e: Exception) {
                completion.completeExceptionally(e)
            } finally { request.recycle() }
        }
        override fun onServiceDisconnected(name: ComponentName) { completion.completeExceptionally(IllegalStateException("PDF worker detached")) }
        override fun onBindingDied(name: ComponentName) { completion.completeExceptionally(IllegalStateException("PDF worker died")) }
        override fun onNullBinding(name: ComponentName) { completion.completeExceptionally(IllegalStateException("PDF worker unavailable")) }
    }
    try {
        val dir = File(app.noBackupFilesDir, "pdf-preparation")
        check(dir.isDirectory || dir.mkdirs())
        val output = File.createTempFile("result-", ".bin", dir)
        resultFile = output
        source = ParcelFileDescriptor.dup(descriptor.fileDescriptor)
        sink = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
        result = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)
        check(output.delete())
        withContext(Dispatchers.Main.immediate) {
            bound = app.bindService(Intent(app, PdfPreparationService::class.java), connection, Context.BIND_AUTO_CREATE)
            check(bound)
        }
        completion.await()
        check(Os.fstat(checkNotNull(result).fileDescriptor).st_size in 1..PDF_MAX_RESULT_BYTES)
        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(checkNotNull(result).fileDescriptor))
            .buffered().use(::readPdfPreparation)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        PdfPreparation.Failed(PdfProblem.WORKER_UNAVAILABLE)
    } finally {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            if (bound) try { app.unbindService(connection) } catch (_: IllegalArgumentException) { /* Already detached. */ }
        }
        runCatching { source?.close() }
        runCatching { sink?.close() }
        runCatching { result?.close() }
        resultFile?.delete()
    }
}
