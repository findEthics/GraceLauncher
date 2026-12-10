package com.galaxyrio.gracelauncher.assistant

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import java.security.MessageDigest

internal const val BUNDLED_PDF_OCR_MODEL_BYTES = 4_113_088L
internal const val BUNDLED_PDF_OCR_MAX_OUTPUT_BYTES = PDF_MAX_PAGE_TEXT_CHARS * 4
private const val BUNDLED_PDF_OCR_MODEL_ASSET = "tessdata/eng.traineddata"
private const val BUNDLED_PDF_OCR_MODEL_SHA256 = "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"

internal class BundledPdfOcrOutputLimitException : IOException(
    "Recognized PDF page text exceeded the $PDF_MAX_PAGE_TEXT_CHARS-character limit.",
)

internal fun validateBundledPdfOcrModelRange(offset: Long, length: Long, fileSize: Long) {
    require(offset >= 0L && length == BUNDLED_PDF_OCR_MODEL_BYTES)
    require(fileSize >= length && offset <= fileSize - length)
}

internal fun decodeBundledPdfOcrText(utf8: ByteArray): String {
    if (utf8.size > BUNDLED_PDF_OCR_MAX_OUTPUT_BYTES) throw BundledPdfOcrOutputLimitException()
    val text = String(utf8, Charsets.UTF_8)
    if (text.length > PDF_MAX_PAGE_TEXT_CHARS) throw BundledPdfOcrOutputLimitException()
    return text
}

internal class BundledPdfOcr(model: ParcelFileDescriptor, offset: Long, length: Long) : AutoCloseable {
    private var nativeHandle: Long

    init {
        validateModelDescriptor(model, offset, length)
        loadNativeLibraries()
        nativeHandle = nativeCreate(model.fd, offset, length)
        check(nativeHandle != 0L) { "Unable to initialize bundled PDF OCR." }
    }

    @Synchronized
    fun recognize(bitmap: Bitmap): String {
        check(nativeHandle != 0L) { "Bundled PDF OCR is closed." }
        require(!bitmap.isRecycled) { "OCR bitmap is unavailable." }
        val bytes = nativeRecognize(nativeHandle, bitmap) ?: throw BundledPdfOcrOutputLimitException()
        return decodeBundledPdfOcrText(bytes)
    }

    @Synchronized
    override fun close() {
        val handle = nativeHandle
        if (handle != 0L) {
            nativeHandle = 0L
            nativeDestroy(handle)
        }
    }

    private external fun nativeCreate(fd: Int, offset: Long, length: Long): Long
    private external fun nativeRecognize(handle: Long, bitmap: Bitmap): ByteArray?
    private external fun nativeDestroy(handle: Long)

    companion object {
        private fun loadNativeLibraries() {
            System.loadLibrary("jpeg")
            System.loadLibrary("pngx")
            System.loadLibrary("leptonica")
            System.loadLibrary("tesseract")
            System.loadLibrary("grace_pdf_ocr")
        }
    }
}

internal fun openBundledPdfOcrModel(context: Context): AssetFileDescriptor {
    val descriptor = context.assets.openFd(BUNDLED_PDF_OCR_MODEL_ASSET)
    try {
        validateBundledPdfOcrModelRange(descriptor.startOffset, descriptor.length, Long.MAX_VALUE)
        return descriptor
    } catch (error: IllegalArgumentException) {
        try {
            descriptor.close()
        } catch (closeError: IOException) {
            error.addSuppressed(closeError)
        }
        throw IOException("Bundled PDF OCR model is unavailable.", error)
    }
}

private fun validateModelDescriptor(model: ParcelFileDescriptor, offset: Long, length: Long) {
    val fd = model.fileDescriptor
    if (!fd.valid()) throw IOException("Bundled PDF OCR model descriptor is closed.")
    val stat = try {
        Os.fstat(fd)
    } catch (error: ErrnoException) {
        throw IOException("Bundled PDF OCR model descriptor is invalid.", error)
    }
    if (!OsConstants.S_ISREG(stat.st_mode)) throw IOException("Bundled PDF OCR model must be a regular file.")
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        throw IOException("Read-only descriptor validation requires Android 11.")
    }
    val flags = try {
        Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
    } catch (error: ErrnoException) {
        throw IOException("Bundled PDF OCR model descriptor is invalid.", error)
    }
    if ((flags and OsConstants.O_ACCMODE) != OsConstants.O_RDONLY) {
        throw IOException("Bundled PDF OCR model descriptor must be read-only.")
    }
    validateBundledPdfOcrModelRange(offset, length, stat.st_size)

    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var position = 0L
    while (position < length) {
        val requested = minOf(buffer.size.toLong(), length - position).toInt()
        val count = try {
            Os.pread(fd, buffer, 0, requested, offset + position)
        } catch (error: Exception) {
            throw IOException("Unable to verify bundled PDF OCR model.", error)
        }
        if (count <= 0 || count > requested) throw IOException("Bundled PDF OCR model is truncated.")
        digest.update(buffer, 0, count)
        position += count
    }
    val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    if (actual != BUNDLED_PDF_OCR_MODEL_SHA256) throw IOException("Bundled PDF OCR model failed integrity validation.")
}
