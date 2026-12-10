package com.galaxyrio.gracelauncher.assistant

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Enumeration
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

internal class AttachmentDocumentPreparationException(message: String) : Exception(message)

/** Local, bounded preparation for UTF-8 text/Markdown and the main XML text part of DOCX files. */
internal object AttachmentDocumentText {
    private const val MIB = 1024 * 1024
    private const val MAX_TEXT_BYTES = MIB
    private const val MAX_DOCX_INPUT_BYTES = 20 * MIB
    private const val MAX_DOCX_EXPANDED_BYTES = 32 * MIB
    private const val MAX_DOCX_ENTRIES = 256
    private const val MAX_MAIN_XML_BYTES = 4 * MIB
    private const val MAX_PACKAGE_XML_BYTES = 64 * 1024
    private const val PACKAGE_CONTENT_TYPES = "[Content_Types].xml"
    private const val ROOT_RELATIONSHIPS = "_rels/.rels"
    private const val MAIN_DOCUMENT = "word/document.xml"
    private const val CONTENT_TYPES_NS = "http://schemas.openxmlformats.org/package/2006/content-types"
    private const val RELATIONSHIPS_NS = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val STRICT_WORD_NS = "http://purl.oclc.org/ooxml/wordprocessingml/main"
    private const val OFFICE_DOCUMENT_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"
    private const val DOCX_MAIN_CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
    private const val EXTERNAL_GENERAL_ENTITIES = "http://xml.org/sax/features/external-general-entities"
    private const val EXTERNAL_PARAMETER_ENTITIES = "http://xml.org/sax/features/external-parameter-entities"
    private const val LEXICAL_HANDLER = "http://xml.org/sax/properties/lexical-handler"

    internal data class Prepared(
        val text: String,
        val scopeNotice: String,
    )

    /** Intake files deliberately have random .bin names; dispatch only by their validated kind. */
    fun prepare(file: File, kind: AttachmentKind): Prepared {
        if (!file.isFile) reject("The selected document is no longer available.")
        return when (kind) {
            AttachmentKind.TXT, AttachmentKind.MARKDOWN -> prepareText(file)
            AttachmentKind.DOCX -> prepareDocx(file)
            else -> reject("Only .txt, .md, and .docx files are supported.")
        }
    }

    private fun prepareText(file: File): Prepared {
        if (file.length() == 0L) reject("The selected document is empty.")
        if (file.length() > MAX_TEXT_BYTES) reject("Text and Markdown files are limited to 1 MiB.")
        val bytes = try {
            file.inputStream().use { readAtMost(it, MAX_TEXT_BYTES) }
        } catch (failure: AttachmentDocumentPreparationException) {
            throw failure
        } catch (_: Exception) {
            reject("The selected document could not be read.")
        }
        if (bytes.isEmpty()) reject("The selected document is empty.")

        val start = if (bytes.startsWithUtf8Bom()) 3 else 0
        if (bytes.startsWithZipSignature()) reject("The selected file is not UTF-8 text.")
        val text = try {
            UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, start, bytes.size - start))
                .toString()
        } catch (_: Exception) {
            reject("The selected file is not valid UTF-8 text.")
        }
        if (text.isBlank()) reject("The selected document is empty.")
        if (utf8Length(text) > MAX_TEXT_BYTES) reject("Text and Markdown files are limited to 1 MiB.")
        return Prepared(text, "Full UTF-8 text contents of this TXT/Markdown file.")
    }

    private fun prepareDocx(file: File): Prepared {
        if (file.length() == 0L) reject("The selected document is empty.")
        if (file.length() > MAX_DOCX_INPUT_BYTES) reject("DOCX files are limited to 20 MiB.")
        try {
            ZipFile(file).use { archive ->
                val entries = archiveEntries(archive)
                val parts = readRequiredParts(archive, entries)
                validateContentTypes(parts.getValue(PACKAGE_CONTENT_TYPES))
                validateRootRelationships(parts.getValue(ROOT_RELATIONSHIPS))
                val bodyText = parseMainDocument(parts.getValue(MAIN_DOCUMENT))
                if (bodyText.isBlank()) reject("The DOCX contains no readable main-document text.")
                if (file.length() > MAX_DOCX_INPUT_BYTES) reject("DOCX files are limited to 20 MiB.")
                return Prepared(
                    bodyText,
                    "Main document body text only (paragraphs and table cells in source order). Headers, footers, footnotes/endnotes, comments, styling, media, external links, and linked or embedded objects are not included.",
                )
            }
        } catch (failure: AttachmentDocumentPreparationException) {
            throw failure
        } catch (failure: Exception) {
            reject("The DOCX is corrupt, encrypted, or unsupported.")
        }
    }

    private fun archiveEntries(archive: ZipFile): List<ZipEntry> {
        val entries = ArrayList<ZipEntry>()
        val names = HashSet<String>()
        val enumeration: Enumeration<out ZipEntry> = archive.entries()
        while (enumeration.hasMoreElements()) {
            if (entries.size == MAX_DOCX_ENTRIES) {
                reject("The DOCX exceeds the 256-entry local processing limit.")
            }
            val entry = enumeration.nextElement()
            if (!names.add(entry.name)) reject("The DOCX contains duplicate archive entries.")
            entries.add(entry)
        }
        val required = setOf(PACKAGE_CONTENT_TYPES, ROOT_RELATIONSHIPS, MAIN_DOCUMENT)
        if (!names.containsAll(required)) reject("The DOCX is not a supported Word document.")
        return entries
    }

    private fun readRequiredParts(archive: ZipFile, entries: List<ZipEntry>): Map<String, ByteArray> {
        val result = HashMap<String, ByteArray>()
        val buffer = ByteArray(8192)
        var expandedBytes = 0L
        for (entry in entries) {
            val partLimit = when (entry.name) {
                MAIN_DOCUMENT -> MAX_MAIN_XML_BYTES
                PACKAGE_CONTENT_TYPES, ROOT_RELATIONSHIPS -> MAX_PACKAGE_XML_BYTES
                else -> null
            }
            val part = partLimit?.let { ByteArrayOutputStream() }
            var entryBytes = 0L
            archive.getInputStream(entry).use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    expandedBytes += count
                    entryBytes += count
                    if (expandedBytes > MAX_DOCX_EXPANDED_BYTES) {
                        reject("The DOCX exceeds the 32 MiB local decompression limit.")
                    }
                    if (partLimit != null && entryBytes > partLimit) {
                        val limit = if (entry.name == MAIN_DOCUMENT) "4 MiB main-document XML" else "64 KiB package XML"
                        reject("The DOCX exceeds the $limit limit.")
                    }
                    part?.write(buffer, 0, count)
                }
            }
            if (part != null) result[entry.name] = part.toByteArray()
        }
        return result
    }

    private fun validateContentTypes(xml: ByteArray) {
        val handler = ContentTypesHandler()
        parseXml(xml, handler)
        if (!handler.hasMainDocument) reject("The DOCX is not a supported Word document.")
    }

    private fun validateRootRelationships(xml: ByteArray) {
        val handler = RootRelationshipsHandler()
        parseXml(xml, handler)
        if (!handler.hasInternalMainDocument) reject("The DOCX is not a supported Word document.")
    }

    private fun parseMainDocument(xml: ByteArray): String {
        val handler = MainDocumentHandler()
        try {
            parseXml(xml, handler)
        } catch (failure: TextBudgetSaxException) {
            reject(failure.message ?: "The extracted document text exceeds the 1 MiB local limit.")
        }
        return handler.text()
    }

    private fun parseXml(bytes: ByteArray, handler: DefaultHandler) {
        try {
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
            }
            val reader = factory.newSAXParser().xmlReader
            reader.setFeature(EXTERNAL_GENERAL_ENTITIES, false)
            reader.setFeature(EXTERNAL_PARAMETER_ENTITIES, false)
            // SAX has no portable disallow-DOCTYPE feature, so reject its lexical event.
            reader.setProperty(LEXICAL_HANDLER, object : DefaultHandler2() {
                override fun startDTD(name: String?, publicId: String?, systemId: String?) {
                    throw SAXException("DOCTYPE declarations are disabled.")
                }
            })
            reader.entityResolver = EntityResolver { _, _ ->
                throw SAXException("External XML entities are disabled.")
            }
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.parse(InputSource(ByteArrayInputStream(bytes)))
        } catch (failure: AttachmentDocumentPreparationException) {
            throw failure
        } catch (failure: Exception) {
            if (failure is TextBudgetSaxException) throw failure
            reject("The DOCX contains corrupt or unsupported XML.")
        }
    }

    private fun readAtMost(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            total += count
            if (total > maxBytes) reject("Text and Markdown files are limited to 1 MiB.")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun ByteArray.startsWithUtf8Bom() =
        size >= 3 && this[0] == 0xEF.toByte() && this[1] == 0xBB.toByte() && this[2] == 0xBF.toByte()

    private fun ByteArray.startsWithZipSignature() =
        size >= 4 && this[0] == 'P'.code.toByte() && this[1] == 'K'.code.toByte() &&
            (this[2] == 0x03.toByte() && this[3] == 0x04.toByte() ||
                this[2] == 0x05.toByte() && this[3] == 0x06.toByte() ||
                this[2] == 0x07.toByte() && this[3] == 0x08.toByte())

    private fun utf8Length(text: String): Int {
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val character = text[index]
            when {
                character.code < 0x80 -> bytes++
                character.code < 0x800 -> bytes += 2
                Character.isHighSurrogate(character) && index + 1 < text.length && Character.isLowSurrogate(text[index + 1]) -> {
                    bytes += 4
                    index++
                }
                Character.isSurrogate(character) -> reject("The selected file is not valid UTF-8 text.")
                else -> bytes += 3
            }
            index++
        }
        return bytes
    }

    private fun elementName(localName: String, qualifiedName: String) =
        localName.ifEmpty { qualifiedName.substringAfter(':') }

    private class ContentTypesHandler : DefaultHandler() {
        var hasMainDocument = false
            private set
        private var rootSeen = false

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            val name = elementName(localName, qName)
            if (!rootSeen) {
                if (uri != CONTENT_TYPES_NS || name != "Types") throw SAXException("Invalid content types XML.")
                rootSeen = true
            } else if (uri == CONTENT_TYPES_NS && name == "Override" && attributes.getValue("PartName") == "/word/document.xml") {
                if (hasMainDocument || attributes.getValue("ContentType") != DOCX_MAIN_CONTENT_TYPE) {
                    throw SAXException("Invalid main document type.")
                }
                hasMainDocument = true
            }
        }

        override fun endDocument() {
            if (!rootSeen || !hasMainDocument) throw SAXException("Missing main document content type.")
        }
    }

    private class RootRelationshipsHandler : DefaultHandler() {
        var hasInternalMainDocument = false
            private set
        private var rootSeen = false

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            val name = elementName(localName, qName)
            if (!rootSeen) {
                if (uri != RELATIONSHIPS_NS || name != "Relationships") throw SAXException("Invalid root relationships XML.")
                rootSeen = true
            } else if (uri == RELATIONSHIPS_NS && name == "Relationship" && attributes.getValue("Type") == OFFICE_DOCUMENT_REL) {
                val target = attributes.getValue("Target")
                if (hasInternalMainDocument || attributes.getValue("TargetMode") == "External" ||
                    target !in setOf(MAIN_DOCUMENT, "/$MAIN_DOCUMENT")
                ) {
                    throw SAXException("Invalid office document relationship.")
                }
                hasInternalMainDocument = true
            }
        }

        override fun endDocument() {
            if (!rootSeen || !hasInternalMainDocument) throw SAXException("Missing main document relationship.")
        }
    }

    private class MainDocumentHandler : DefaultHandler() {
        private data class Row(var cells: Int = 0)

        private val output = StringBuilder()
        private val rows = ArrayList<Row>()
        private var outputBytes = 0
        private var rootSeen = false
        private var bodySeen = 0
        private var bodyDepth = 0
        private var textDepth = 0

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            val name = elementName(localName, qName)
            if (!rootSeen) {
                if (name != "document" || uri !in setOf(WORD_NS, STRICT_WORD_NS)) {
                    throw SAXException("Invalid main document XML root.")
                }
                rootSeen = true
                return
            }
            if (uri !in setOf(WORD_NS, STRICT_WORD_NS)) return
            when (name) {
                "body" -> {
                    bodySeen++
                    if (bodySeen != 1 || bodyDepth != 0) throw SAXException("Invalid document body.")
                    bodyDepth = 1
                }
                "t" -> if (bodyDepth > 0) textDepth++
                "tab" -> if (bodyDepth > 0) append("\t")
                "br", "cr" -> if (bodyDepth > 0) append("\n")
                "tr" -> if (bodyDepth > 0) rows.add(Row())
                "tc" -> if (bodyDepth > 0 && rows.isNotEmpty()) {
                    val row = rows.last()
                    if (row.cells > 0) {
                        trimParagraphBreak()
                        append("\t")
                    }
                    row.cells++
                }
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            if (uri !in setOf(WORD_NS, STRICT_WORD_NS)) return
            when (elementName(localName, qName)) {
                "t" -> if (bodyDepth > 0 && textDepth > 0) textDepth--
                "p" -> if (bodyDepth > 0) append("\n", allowFinalSeparator = true)
                "tr" -> if (bodyDepth > 0 && rows.isNotEmpty()) {
                    rows.removeAt(rows.lastIndex)
                    trimParagraphBreak()
                    append("\n", allowFinalSeparator = true)
                }
                "body" -> if (bodyDepth > 0) bodyDepth--
            }
        }

        override fun characters(characters: CharArray, start: Int, length: Int) {
            if (bodyDepth > 0 && textDepth > 0) append(String(characters, start, length))
        }

        override fun endDocument() {
            if (!rootSeen || bodySeen != 1 || bodyDepth != 0) throw SAXException("Missing document body.")
            trimParagraphBreak()
        }

        fun text() = output.toString()

        private fun append(value: String, allowFinalSeparator: Boolean = false) {
            val bytes = utf8Length(value)
            if (outputBytes + bytes > MAX_TEXT_BYTES &&
                !(allowFinalSeparator && value == "\n" && outputBytes == MAX_TEXT_BYTES)
            ) {
                throw TextBudgetSaxException("The extracted document text exceeds the 1 MiB local preparation limit.")
            }
            output.append(value)
            outputBytes += bytes
        }

        private fun trimParagraphBreak() {
            if (output.isNotEmpty() && output.last() == '\n') {
                output.setLength(output.length - 1)
                outputBytes--
            }
        }
    }

    private class TextBudgetSaxException(message: String) : SAXException(message)

    private fun reject(message: String): Nothing = throw AttachmentDocumentPreparationException(message)
}
