package com.galaxyrio.gracelauncher.assistant

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlin.math.min

internal const val PDF_MAX_RESULT_BYTES = 1024L * 1024
private const val PDF_WIRE_VERSION = 2

internal class PdfBoundedOutput(private val target: OutputStream, private val limit: Long) : OutputStream() {
    private var written = 0L

    init { require(limit >= 0) }

    override fun write(b: Int) {
        if (written >= limit) throw IOException("PDF output limit")
        target.write(b)
        written++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
        if (len.toLong() > limit - written) throw IOException("PDF output limit")
        target.write(b, off, len)
        written += len
    }
}

private class PdfBoundedInput(private val source: InputStream, private val limit: Long) : InputStream() {
    private var read = 0L

    override fun read(): Int {
        val value = source.read()
        if (value >= 0) {
            if (read >= limit) throw IOException("PDF input limit")
            read++
        }
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || length > buffer.size - offset) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        val remaining = limit - read
        if (remaining <= 0) return if (read() < 0) -1 else throw IOException("PDF input limit")
        val count = source.read(buffer, offset, min(length.toLong(), remaining).toInt())
        if (count > 0) read += count
        return count
    }
}

internal fun writePdfPreparation(output: OutputStream, result: PdfPreparation) {
    val out = DataOutputStream(PdfBoundedOutput(output, PDF_MAX_RESULT_BYTES))
    out.writeInt(PDF_WIRE_VERSION)
    when (result) {
        is PdfPreparation.Failed -> {
            out.writeInt(0)
            out.writeInt(result.problem.ordinal)
            out.writeInt(result.totalPages ?: -1)
            out.writeInt(if (result.selected == null) 0 else 1)
            result.selected?.let { out.writeInt(it.first); out.writeInt(it.last) }
        }
        is PdfPreparation.Ready -> {
            validatePdfPages(result)
            out.writeInt(1)
            out.writeInt(result.totalPages)
            out.writeInt(result.selected.first)
            out.writeInt(result.selected.last)
            for (page in result.pages) {
                out.writeInt(page.number)
                when (page) {
                    is PdfPageData.OcrText -> {
                        out.writeInt(0)
                        writeSize(out, page.size)
                        writeText(out, page.text)
                    }
                    is PdfPageData.NoTextRecognized -> {
                        out.writeInt(1)
                        writeSize(out, page.size)
                    }
                    is PdfPageData.OcrFailed -> {
                        out.writeInt(2)
                        out.writeInt(if (page.size == null) 0 else 1)
                        page.size?.let { writeSize(out, it) }
                    }
                    is PdfPageData.OcrOverLimit -> {
                        out.writeInt(3)
                        writeSize(out, page.size)
                    }
                    is PdfPageData.Raster -> throw IOException("PDF pixels cannot cross the worker boundary")
                }
            }
        }
    }
    out.flush()
}

internal fun readPdfPreparation(input: InputStream): PdfPreparation {
    val data = DataInputStream(PdfBoundedInput(input, PDF_MAX_RESULT_BYTES))
    fun checked(ok: Boolean) { if (!ok) throw IOException("Invalid PDF worker result") }
    fun problem(): PdfProblem = PdfProblem.entries.getOrNull(data.readInt()) ?: throw IOException("Invalid PDF problem")
    fun size(): PdfRasterSize {
        val value = PdfRasterSize(data.readInt(), data.readInt())
        checked(validPdfRasterSize(value))
        return value
    }
    fun text(): String {
        val length = data.readInt()
        checked(length in 1..PDF_MAX_PAGE_TEXT_CHARS * 4)
        val bytes = ByteArray(length).also(data::readFully)
        val value = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
        checked(value.isNotBlank() && value.length <= PDF_MAX_PAGE_TEXT_CHARS)
        return value
    }

    checked(data.readInt() == PDF_WIRE_VERSION)
    val result = when (data.readInt()) {
        0 -> {
            val p = problem()
            val count = data.readInt()
            checked(count >= -1)
            val hasSelected = data.readInt()
            checked(hasSelected in 0..1)
            val selected = if (hasSelected == 1) PdfPageRange(data.readInt(), data.readInt()) else null
            PdfPreparation.Failed(p, count.takeUnless { it == -1 }, selected)
        }
        1 -> {
            val count = data.readInt()
            val range = PdfPageRange(data.readInt(), data.readInt())
            checked(count in 1..PDF_MAX_PAGES && range.first >= 1 && range.last <= count &&
                range.last.toLong() - range.first in 0 until PDF_MAX_SELECTED_PAGES.toLong())
            val pages = (range.first..range.last).map { number ->
                checked(data.readInt() == number)
                when (data.readInt()) {
                    0 -> PdfPageData.OcrText(number, size(), text())
                    1 -> PdfPageData.NoTextRecognized(number, size())
                    2 -> {
                        val hasSize = data.readInt()
                        checked(hasSize in 0..1)
                        PdfPageData.OcrFailed(number, if (hasSize == 1) size() else null)
                    }
                    3 -> PdfPageData.OcrOverLimit(number, size())
                    else -> throw IOException("Invalid PDF page type")
                }
            }
            PdfPreparation.Ready(count, range, pages).also(::validatePdfPages)
        }
        else -> throw IOException("Invalid PDF result type")
    }
    if (data.read() != -1) throw IOException("Unexpected trailing PDF worker data")
    return result
}

private fun writeSize(out: DataOutputStream, size: PdfRasterSize) {
    if (!validPdfRasterSize(size)) throw IOException("Invalid PDF raster dimensions")
    out.writeInt(size.width)
    out.writeInt(size.height)
}

private fun writeText(out: DataOutputStream, text: String) {
    if (text.isBlank() || text.length > PDF_MAX_PAGE_TEXT_CHARS) throw IOException("Invalid PDF OCR text")
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size !in 1..PDF_MAX_PAGE_TEXT_CHARS * 4) throw IOException("Invalid PDF OCR text")
    out.writeInt(bytes.size)
    out.write(bytes)
}

private fun validatePdfPages(result: PdfPreparation.Ready) {
    val range = result.selected
    if (result.totalPages !in 1..PDF_MAX_PAGES || range.first < 1 || range.last > result.totalPages ||
        range.last.toLong() - range.first !in 0 until PDF_MAX_SELECTED_PAGES.toLong() ||
        result.pages.map { it.number } != (range.first..range.last).toList()) throw IOException("Invalid PDF coverage")
    for (page in result.pages) when (page) {
        is PdfPageData.OcrText -> {
            if (!validPdfRasterSize(page.size) || page.text.isBlank() || page.text.length > PDF_MAX_PAGE_TEXT_CHARS)
                throw IOException("Invalid PDF OCR text")
        }
        is PdfPageData.NoTextRecognized -> if (!validPdfRasterSize(page.size)) throw IOException("Invalid PDF page size")
        is PdfPageData.OcrFailed -> if (page.size != null && !validPdfRasterSize(page.size)) throw IOException("Invalid PDF page size")
        is PdfPageData.OcrOverLimit -> if (!validPdfRasterSize(page.size)) throw IOException("Invalid PDF page size")
        is PdfPageData.Raster -> throw IOException("PDF pixels cannot cross the worker boundary")
    }
}
