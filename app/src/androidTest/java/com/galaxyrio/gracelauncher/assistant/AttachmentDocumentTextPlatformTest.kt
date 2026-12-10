package com.galaxyrio.gracelauncher.assistant

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AttachmentDocumentTextPlatformTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun parsesOrdinaryDocxParagraphsAndTableCellsInOrder() = withDocx(
        mainXml(paragraph("First") + "<w:tbl><w:tr>" +
            "<w:tc>${paragraph("A")}</w:tc><w:tc>${paragraph("B")}</w:tc>" +
            "</w:tr></w:tbl>" + paragraph("Last")),
    ) { file ->
        assertEquals("First\nA\tB\nLast", AttachmentDocumentText.prepare(file, AttachmentKind.DOCX).text)
    }

    @Test fun rejectsInternalDoctypeBeforeResolvingFileEntity() {
        val entity = File.createTempFile("attachment-xxe-", ".txt", context.cacheDir)
        try {
            entity.writeText("XXE-SENTINEL")
            val xml = """<!DOCTYPE w:document [<!ENTITY xxe SYSTEM "${entity.toURI()}">]>
                <w:document xmlns:w="$WORD_NS"><w:body>${paragraph("before&xxe;after")}</w:body></w:document>"""
            withDocx(xml) { assertRejected(it) }
        } finally {
            entity.delete()
        }
    }

    @Test fun rejectsExternalDtdAndEntityWithoutNetworkResolution() {
        val dtd = File.createTempFile("attachment-dtd-", ".dtd", context.cacheDir)
        try {
            dtd.writeText("<!ENTITY xxe 'EXTERNAL-DTD-SENTINEL'>")
            val xml = """<!DOCTYPE w:document SYSTEM "${dtd.toURI()}">
                <w:document xmlns:w="$WORD_NS"><w:body>${paragraph("before&xxe;after")}</w:body></w:document>"""
            withDocx(xml) { assertRejected(it) }
        } finally {
            dtd.delete()
        }
    }

    private fun assertRejected(file: File) {
        try {
            AttachmentDocumentText.prepare(file, AttachmentKind.DOCX)
            fail("Expected fail-closed DOCTYPE rejection")
        } catch (failure: AttachmentDocumentPreparationException) {
            assertTrue("Unexpected safe message: ${failure.message}", failure.message.orEmpty().contains("corrupt", ignoreCase = true))
        }
    }

    private fun withDocx(documentXml: String, block: (File) -> Unit) {
        val file = File.createTempFile("attachment-document-", ".bin", context.cacheDir)
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.add("[Content_Types].xml", CONTENT_TYPES)
                zip.add("_rels/.rels", ROOT_RELATIONSHIPS)
                zip.add("word/document.xml", documentXml)
            }
            block(file)
        } finally {
            file.delete()
        }
    }

    private fun ZipOutputStream.add(name: String, value: String) {
        putNextEntry(ZipEntry(name))
        write(value.toByteArray(UTF_8))
        closeEntry()
    }

    private fun mainXml(body: String) =
        """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="$WORD_NS"><w:body>$body</w:body></w:document>"""

    private fun paragraph(text: String) = "<w:p><w:r><w:t>$text</w:t></w:r></w:p>"

    private companion object {
        const val WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        const val CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"""
        const val ROOT_RELATIONSHIPS = """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""
    }
}
