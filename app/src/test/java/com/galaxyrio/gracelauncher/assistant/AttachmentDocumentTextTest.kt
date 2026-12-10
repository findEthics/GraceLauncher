package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets.UTF_8
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AttachmentDocumentTextTest {
    @Test fun textAndMarkdownAcceptLeadingBomAndPreserveUtf8() {
        val text = "Café\nSecond line"
        for (kind in listOf(AttachmentKind.TXT, AttachmentKind.MARKDOWN)) {
            val result = withFile(kind, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(UTF_8)) {
                AttachmentDocumentText.prepare(it, kind)
            }
            assertEquals(text, result.text)
        }
    }

    @Test fun rejectsEmptyWhitespaceMalformedAndOversizePlainText() {
        assertRejected(AttachmentKind.TXT, byteArrayOf(), "empty")
        assertRejected(AttachmentKind.MARKDOWN, " \n\t".toByteArray(UTF_8), "empty")
        assertRejected(AttachmentKind.TXT, byteArrayOf(0xC3.toByte(), 0x28), "UTF-8")
        assertRejected(AttachmentKind.TXT, ByteArray(1024 * 1024 + 1) { 'x'.code.toByte() }, "1 MiB")
    }

    @Test fun acceptsExactPlainTextAndDocxInputAndOutputLimits() {
        val exactText = "x".repeat(1024 * 1024)
        val plain = withFile(AttachmentKind.TXT, exactText.toByteArray(UTF_8)) { AttachmentDocumentText.prepare(it, AttachmentKind.TXT) }
        assertEquals(exactText, plain.text)

        val exactDocxText = docx(paragraph(exactText))
        val fromDocx = withFile(AttachmentKind.DOCX, exactDocxText) { AttachmentDocumentText.prepare(it, AttachmentKind.DOCX) }
        assertEquals(exactText, fromDocx.text)

        val exactDocxInput = docxWithRawSize(20 * 1024 * 1024)
        assertEquals(20 * 1024 * 1024, exactDocxInput.size)
        val fromExactDocx = withFile(AttachmentKind.DOCX, exactDocxInput) { AttachmentDocumentText.prepare(it, AttachmentKind.DOCX) }
        assertEquals("ok", fromExactDocx.text)
    }

    @Test fun docxPreservesBodyParagraphsAndTableOrderAndReportsScope() {
        val body = paragraph("First") + "<w:tbl><w:tr>" +
            "<w:tc>${paragraph("A")}${paragraph("A2")}</w:tc>" +
            "<w:tc>${paragraph("B")}</w:tc></w:tr><w:tr>" +
            "<w:tc>${paragraph("C")}</w:tc></w:tr></w:tbl>" + paragraph("Last")
        val bytes = docx(body, mapOf("word/header1.xml" to mainXml(paragraph("not in scope")).toByteArray(UTF_8)))

        val result = withFile(AttachmentKind.DOCX, bytes) { AttachmentDocumentText.prepare(it, AttachmentKind.DOCX) }

        assertEquals("First\nA\nA2\tB\nC\nLast", result.text)
        assertTrue(result.scopeNotice.contains("main document", ignoreCase = true))
        assertTrue(result.scopeNotice.contains("headers", ignoreCase = true))
    }

    @Test fun rejectsSpoofedCorruptAndEntityBearingDocx() {
        assertRejected(AttachmentKind.DOCX, "not a Word file".toByteArray(UTF_8), "DOCX")
        assertRejected(AttachmentKind.DOCX, byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()), "encrypted")
        assertRejected(AttachmentKind.MARKDOWN, zip("word/document.xml" to mainXml(paragraph("spoof")).toByteArray(UTF_8)), "text")
        assertRejected(AttachmentKind.DOCX, zip("unrelated.txt" to byteArrayOf(1)), "DOCX")

        val entity = File.createTempFile("attachment-xxe-", ".txt")
        try {
            entity.writeText("XXE-SENTINEL")
            val externalEntity = """<!DOCTYPE w:document [<!ENTITY xxe SYSTEM "${entity.toURI()}">]><w:document xmlns:w="$WORD_NS"><w:body><w:p><w:r><w:t>before&xxe;after</w:t></w:r></w:p></w:body></w:document>"""
            assertRejected(AttachmentKind.DOCX, docxXml(externalEntity), "corrupt")
        } finally {
            entity.delete()
        }
    }

    @Test fun rejectsExtractedTextOverBudgetRatherThanTruncating() {
        val oversizedBody = paragraph("x".repeat(1024 * 1024 + 1))
        assertRejected(AttachmentKind.DOCX, docx(oversizedBody), "1 MiB")
    }

    @Test fun capsDocxEntryCountAndActualExpandedBytes() {
        val exactEntryLimit = (0 until 253).associateTo(linkedMapOf()) { "custom/$it.bin" to byteArrayOf() }
        val atEntryLimit = withFile(AttachmentKind.DOCX, docx(paragraph("ok"), exactEntryLimit)) { AttachmentDocumentText.prepare(it, AttachmentKind.DOCX) }
        assertEquals("ok", atEntryLimit.text)

        val extras = (0 until 254).associateTo(linkedMapOf()) { "custom/$it.bin" to byteArrayOf() }
        assertRejected(AttachmentKind.DOCX, docx(paragraph("ok"), extras), "256-entry local processing limit")

        val body = paragraph("ok")
        val baseExpandedBytes = CONTENT_TYPES.toByteArray(UTF_8).size + ROOT_RELATIONSHIPS.toByteArray(UTF_8).size + mainXml(body).toByteArray(UTF_8).size
        val atExpandedLimit = withFile(AttachmentKind.DOCX, docx(body, expandedExtraBytes = 32L * 1024 * 1024 - baseExpandedBytes)) {
            AttachmentDocumentText.prepare(it, AttachmentKind.DOCX)
        }
        assertEquals("ok", atExpandedLimit.text)
        assertRejected(AttachmentKind.DOCX, docx(body, expandedExtraBytes = 32L * 1024 * 1024 - baseExpandedBytes + 1), "32 MiB")

        val xmlBase = mainXml(paragraph("ok"))
        val atMainXmlLimit = xmlBase.replace("</w:body>", " ".repeat(4 * 1024 * 1024 - xmlBase.toByteArray(UTF_8).size) + "</w:body>")
        val atMainXml = withFile(AttachmentKind.DOCX, docxXml(atMainXmlLimit)) { AttachmentDocumentText.prepare(it, AttachmentKind.DOCX) }
        assertEquals("ok", atMainXml.text)
        val overMainXml = atMainXmlLimit.replace("</w:body>", " </w:body>")
        assertRejected(AttachmentKind.DOCX, docxXml(overMainXml), "4 MiB")

        val exactPackageXml = CONTENT_TYPES.replace("</Types>", " ".repeat(64 * 1024 - CONTENT_TYPES.toByteArray(UTF_8).size) + "</Types>")
        val atPackageXml = withFile(AttachmentKind.DOCX, docxXml(mainXml(body), contentTypes = exactPackageXml)) {
            AttachmentDocumentText.prepare(it, AttachmentKind.DOCX)
        }
        assertEquals("ok", atPackageXml.text)
        val overPackageXml = exactPackageXml.replace("</Types>", " </Types>")
        assertRejected(AttachmentKind.DOCX, docxXml(mainXml(body), contentTypes = overPackageXml), "64 KiB")
    }

    @Test fun rejectsOversizeDocxInputBeforeOpeningTheArchive() {
        val file = File.createTempFile("oversize-attachment-", ".docx")
        try {
            RandomAccessFile(file, "rw").use { it.setLength(20L * 1024 * 1024 + 1) }
            assertRejected(file, AttachmentKind.DOCX, "20 MiB")
        } finally {
            file.delete()
        }
    }

    private fun assertRejected(kind: AttachmentKind, bytes: ByteArray, expected: String) {
        withFile(kind, bytes) { assertRejected(it, kind, expected) }
    }

    private fun assertRejected(file: File, kind: AttachmentKind, expected: String) {
        try {
            AttachmentDocumentText.prepare(file, kind)
            fail("Expected preparation rejection containing '$expected'")
        } catch (failure: AttachmentDocumentPreparationException) {
            assertTrue("Unexpected safe message: ${failure.message}", failure.message.orEmpty().contains(expected, ignoreCase = true))
        }
    }

    private fun <T> withFile(kind: AttachmentKind, bytes: ByteArray, block: (File) -> T): T {
        val extension = when (kind) {
            AttachmentKind.TXT -> "txt"
            AttachmentKind.MARKDOWN -> "md"
            AttachmentKind.DOCX -> "docx"
            else -> error("Unsupported test attachment kind: $kind")
        }
        val file = File.createTempFile("attachment-", ".$extension")
        try {
            file.writeBytes(bytes)
            return block(file)
        } finally {
            file.delete()
        }
    }

    private fun paragraph(text: String) = "<w:p><w:r><w:t>$text</w:t></w:r></w:p>"

    private fun mainXml(body: String) = """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="$WORD_NS"><w:body>$body</w:body></w:document>"""

    private fun docx(
        body: String,
        extras: Map<String, ByteArray> = emptyMap(),
        expandedExtraBytes: Long = 0,
    ) = docxXml(mainXml(body), extras, expandedExtraBytes = expandedExtraBytes)

    private fun docxXml(
        documentXml: String,
        extras: Map<String, ByteArray> = emptyMap(),
        contentTypes: String = CONTENT_TYPES,
        expandedExtraBytes: Long = 0,
    ): ByteArray = zip(
        "[Content_Types].xml" to contentTypes.toByteArray(UTF_8),
        "_rels/.rels" to ROOT_RELATIONSHIPS.toByteArray(UTF_8),
        "word/document.xml" to documentXml.toByteArray(UTF_8),
        *extras.map { it.key to it.value }.toTypedArray(),
        expandedExtraBytes = expandedExtraBytes,
    )

    private fun docxWithRawSize(targetSize: Int): ByteArray {
        fun build(paddingBytes: Int): ByteArray {
            val output = ByteArrayOutputStream()
            val padding = ByteArray(8192)
            val crc = CRC32()
            var remaining = paddingBytes
            while (remaining > 0) {
                val count = minOf(padding.size, remaining)
                crc.update(padding, 0, count)
                remaining -= count
            }
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("[Content_Types].xml"))
                zip.write(CONTENT_TYPES.toByteArray(UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("_rels/.rels"))
                zip.write(ROOT_RELATIONSHIPS.toByteArray(UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("word/document.xml"))
                zip.write(mainXml(paragraph("ok")).toByteArray(UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("custom/padding.bin").apply {
                    method = ZipEntry.STORED
                    size = paddingBytes.toLong()
                    compressedSize = paddingBytes.toLong()
                    this.crc = crc.value
                })
                remaining = paddingBytes
                while (remaining > 0) {
                    val count = minOf(padding.size.toLong(), remaining.toLong()).toInt()
                    zip.write(padding, 0, count)
                    remaining -= count
                }
                zip.closeEntry()
            }
            return output.toByteArray()
        }

        val baseSize = build(0).size
        val result = build(targetSize - baseSize)
        check(result.size == targetSize)
        return result
    }

    private fun zip(vararg entries: Pair<String, ByteArray>, expandedExtraBytes: Long = 0): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
            if (expandedExtraBytes > 0) {
                zip.putNextEntry(ZipEntry("custom/expanded.bin"))
                val block = ByteArray(8192)
                var remaining = expandedExtraBytes
                while (remaining > 0) {
                    val count = minOf(block.size.toLong(), remaining).toInt()
                    zip.write(block, 0, count)
                    remaining -= count
                }
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private companion object {
        const val WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        const val CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"""
        const val ROOT_RELATIONSHIPS = """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""
    }
}
