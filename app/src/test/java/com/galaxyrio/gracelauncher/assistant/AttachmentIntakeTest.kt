package com.galaxyrio.gracelauncher.assistant

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AttachmentIntakeTest {
    @Test
    fun contentUriStagesUnderPrivateRandomNameAndDoesNotUseProviderNameAsPath() = withHarness {
        val uri = "content://provider/docs/1"
        val bytes = "%PDF-1.7\nbody".toByteArray()
        source.add(uri, "../../outside.pdf", "application/pdf", bytes)

        val attachment = staged(runBlocking { intake.stage(uri) })

        assertEquals(AttachmentKind.PDF, attachment.kind)
        assertEquals(bytes.size.toLong(), attachment.sizeBytes)
        assertArrayEquals(bytes, attachment.file.readBytes())
        assertFalse(attachment.file.name.contains("outside"))
        assertTrue(attachment.file.name.startsWith("stage-"))
        assertEquals(cacheDir.resolve("ask-grace-attachments").canonicalFile,
            attachment.file.parentFile.parentFile.canonicalFile)
    }

    @Test
    fun rejectsNonContentAndAppOwnedAuthoritiesBeforeCallingProvider() = withHarness {
        val outside = File(cacheDir, "must-not-read.txt").apply { writeText("secret") }
        val inputs = listOf(
            "file://${outside.absolutePath}" to AttachmentIntakeFailure.INVALID_URI,
            "https://example.com/a.pdf" to AttachmentIntakeFailure.INVALID_URI,
            "content://com.galaxyrio.gracelauncher/private/1" to AttachmentIntakeFailure.PRIVATE_URI,
            "content://com.galaxyrio.gracelauncher.files/private/1" to AttachmentIntakeFailure.PRIVATE_URI,
        )

        inputs.forEach { (uri, reason) ->
            assertRejected(runBlocking { intake.stage(uri) }, reason)
        }

        assertEquals(0, source.providerCalls)
        assertTrue(outside.exists())
        assertTrue(sessionStageFiles().isEmpty())
    }

    @Test
    fun detectsSupportedBinaryFormatsFromBytesAndRequiresDocxHintForGenericZip() = withHarness {
        val cases = listOf(
            Triple("jpeg", null, "application/octet-stream" to byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0x00)),
            Triple("png", null, "application/octet-stream" to pngHeader()),
            Triple("webp", null, "application/octet-stream" to webpHeader()),
            Triple("pdf", null, "application/octet-stream" to "%PDF-1.7\n".toByteArray()),
            Triple("word", "report.docx", "application/zip" to zipHeader()),
        )

        cases.forEach { (id, name, metadata) ->
            val uri = "content://provider/$id"
            source.add(uri, name, metadata.first, metadata.second)
            val result = staged(runBlocking { intake.stage(uri) })
            assertEquals(id, when (result.kind) {
                AttachmentKind.JPEG -> "jpeg"
                AttachmentKind.PNG -> "png"
                AttachmentKind.WEBP -> "webp"
                AttachmentKind.PDF -> "pdf"
                AttachmentKind.DOCX -> "word"
                else -> "text"
            })
        }

        val genericZip = "content://provider/archive"
        source.add(genericZip, "archive.zip", "application/zip", zipHeader())
        assertRejected(runBlocking { intake.stage(genericZip) }, AttachmentIntakeFailure.UNSUPPORTED)
    }

    @Test
    fun rejectsConflictingRecognizedHintsAndBytesThatDisagreeWithHints() = withHarness {
        val conflicting = "content://provider/conflicting"
        source.add(conflicting, "photo.jpg", "image/png", pngHeader())
        assertRejected(runBlocking { intake.stage(conflicting) }, AttachmentIntakeFailure.TYPE_MISMATCH)

        val badBytes = "content://provider/bad-bytes"
        source.add(badBytes, "photo.png", "image/png", byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()))
        assertRejected(runBlocking { intake.stage(badBytes) }, AttachmentIntakeFailure.CORRUPT)
        assertTrue(sessionStageFiles().isEmpty())
    }

    @Test
    fun resolvesTextSubtypeFromMetadataAndLeavesUtf8ValidationToPreparation() = withHarness {
        val markdown = "content://provider/notes"
        val raw = byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x20)
        source.add(markdown, "notes.md", "text/plain", raw)
        val item = staged(runBlocking { intake.stage(markdown) })
        assertEquals(AttachmentKind.MARKDOWN, item.kind)
        assertArrayEquals(raw, item.file.readBytes())

        val plain = "content://provider/plain"
        source.add(plain, "readme.txt", "application/octet-stream", "hello".toByteArray())
        assertEquals(AttachmentKind.TXT, staged(runBlocking { intake.stage(plain) }).kind)
    }

    @Test
    fun textLimitCountsStreamedBytesAndStopsAtFirstExcessByte() = withHarness {
        assertEquals(1_048_576L, AttachmentIntake.TEXT_LIMIT_BYTES)
        val uri = "content://provider/large-text"
        lateinit var input: CountingInputStream
        source.add(uri, "large.txt", "text/plain") {
            input = CountingInputStream(AttachmentIntake.TEXT_LIMIT_BYTES + 1)
            input
        }

        assertRejected(runBlocking { intake.stage(uri) }, AttachmentIntakeFailure.TOO_LARGE)
        assertEquals(AttachmentIntake.TEXT_LIMIT_BYTES + 1, input.bytesRead)
        assertTrue(sessionStageFiles().isEmpty())
    }

    @Test
    fun acceptsEachFormatAtItsExactRawByteLimit() = withHarness {
        val textUri = "content://provider/text-at-limit"
        source.add(textUri, "limit.txt", "text/plain") {
            CountingInputStream(AttachmentIntake.TEXT_LIMIT_BYTES)
        }
        assertEquals(AttachmentIntake.TEXT_LIMIT_BYTES,
            staged(runBlocking { intake.stage(textUri) }).sizeBytes)

        val imageUri = "content://provider/image-at-limit"
        source.add(imageUri, "limit.png", "image/png") {
            CountingInputStream(AttachmentIntake.BINARY_LIMIT_BYTES, pngHeader())
        }
        assertEquals(AttachmentIntake.BINARY_LIMIT_BYTES,
            staged(runBlocking { intake.stage(imageUri) }).sizeBytes)
    }

    @Test
    fun binaryLimitCountsStreamedBytesAndStopsAtFirstExcessByte() = withHarness {
        assertEquals(20L * 1024 * 1024, AttachmentIntake.BINARY_LIMIT_BYTES)
        val uri = "content://provider/large-image"
        lateinit var input: CountingInputStream
        source.add(uri, "large.png", "image/png") {
            input = CountingInputStream(AttachmentIntake.BINARY_LIMIT_BYTES + 1, pngHeader())
            input
        }

        assertRejected(runBlocking { intake.stage(uri) }, AttachmentIntakeFailure.TOO_LARGE)
        assertEquals(AttachmentIntake.BINARY_LIMIT_BYTES + 1, input.bytesRead)
        assertTrue(sessionStageFiles().isEmpty())
    }

    @Test
    fun providerFailureRemovesPartialReplacementAndKeepsPreviousItem() = withHarness {
        val valid = "content://provider/valid"
        source.add(valid, "one.txt", "text/plain", "original".toByteArray())
        val previous = staged(runBlocking { intake.stage(valid) })

        val broken = "content://provider/broken"
        source.add(broken, "two.png", "image/png") { FailsAfterPrefix(pngHeader() + byteArrayOf(1, 2, 3, 4, 5, 6)) }
        assertRejected(runBlocking { intake.stage(broken) }, AttachmentIntakeFailure.UNREADABLE)

        assertSame(previous, intake.active)
        assertTrue(previous.file.exists())
        assertArrayEquals("original".toByteArray(), previous.file.readBytes())
        assertEquals(listOf(previous.file), sessionStageFiles())
    }

    @Test
    fun successfulReplacementDeletesPreviousAndDuplicateDeliveryDoesNotAccumulate() = withHarness {
        val first = "content://provider/one"
        val second = "content://provider/two"
        source.add(first, "one.txt", "text/plain", "one".toByteArray())
        source.add(second, "two.txt", "text/plain", "two".toByteArray())

        val old = staged(runBlocking { intake.stage(first) })
        val replacement = staged(runBlocking { intake.stage(second) })
        assertNotSame(old, replacement)
        assertFalse(old.file.exists())
        assertSame(replacement, intake.active)

        val repeated = staged(runBlocking { intake.stage(second) })
        assertFalse(replacement.file.exists())
        assertSame(repeated, intake.active)
        assertEquals(listOf(repeated.file), sessionStageFiles())
    }

    @Test
    fun cancellationDeletesInProgressFileAndRetainsPreviousItem() = withHarness {
        val valid = "content://provider/valid"
        source.add(valid, "one.txt", "text/plain", "original".toByteArray())
        val previous = staged(runBlocking { intake.stage(valid) })

        val enteredRead = CountDownLatch(1)
        val blocked = "content://provider/blocked"
        source.add(blocked, "two.png", "image/png") { BlockingInputStream(pngHeader(), enteredRead) }

        runBlocking {
            val job = async(Dispatchers.IO) { intake.stage(blocked) }
            assertTrue(withContext(Dispatchers.IO) { enteredRead.await(5, TimeUnit.SECONDS) })
            job.cancelAndJoin()
        }

        assertSame(previous, intake.active)
        assertTrue(previous.file.exists())
        assertEquals(listOf(previous.file), sessionStageFiles())
    }

    @Test
    fun removalDuringReadCannotRestoreLateAttachment() = withHarness {
        val enteredRead = CountDownLatch(1)
        val uri = "content://provider/blocked"
        source.add(uri, "pending.png", "image/png") { BlockingInputStream(pngHeader(), enteredRead) }

        runBlocking {
            val job = async(Dispatchers.IO) { intake.stage(uri) }
            assertTrue(withContext(Dispatchers.IO) { enteredRead.await(5, TimeUnit.SECONDS) })
            intake.remove()
            assertRejected(job.await(), AttachmentIntakeFailure.SUPERSEDED)
        }

        assertNull(intake.active)
        assertTrue(sessionStageFiles().isEmpty())
    }

    @Test
    fun concurrentReplacementCancelsOlderReadAndKeepsOnlyNewestItem() = withHarness {
        val enteredRead = CountDownLatch(1)
        val older = "content://provider/older"
        val newer = "content://provider/newer"
        source.add(older, "older.png", "image/png") { BlockingInputStream(pngHeader(), enteredRead) }
        source.add(newer, "newer.txt", "text/plain", "newest".toByteArray())

        runBlocking {
            val oldJob = async(Dispatchers.IO) { intake.stage(older) }
            assertTrue(withContext(Dispatchers.IO) { enteredRead.await(5, TimeUnit.SECONDS) })
            val newJob = async(Dispatchers.IO) { intake.stage(newer) }
            assertRejected(oldJob.await(), AttachmentIntakeFailure.SUPERSEDED)
            val newest = staged(newJob.await())
            assertEquals("newest", newest.file.readText())
            assertSame(newest, intake.active)
        }

        assertEquals(1, sessionStageFiles().size)
    }

    @Test
    fun removeAndCloseDeleteOwnedBytesAndInvalidatePendingResults() = withHarness {
        val uri = "content://provider/one"
        source.add(uri, "one.txt", "text/plain", "one".toByteArray())
        val item = staged(runBlocking { intake.stage(uri) })

        intake.remove()
        assertNull(intake.active)
        assertFalse(item.file.exists())

        source.add(uri, "two.txt", "text/plain", "two".toByteArray())
        val replacement = staged(runBlocking { intake.stage(uri) })
        intake.close()
        assertFalse(replacement.file.exists())
        assertRejected(runBlocking { intake.stage(uri) }, AttachmentIntakeFailure.CLOSED)
    }

    @Test
    fun startupSweepPreservesLiveSessionEvenWhenItsLeaseLooksOld() = withHarness {
        val activeUri = "content://provider/active"
        source.add(activeUri, "active.txt", "text/plain", "active".toByteArray())
        val active = staged(runBlocking { intake.stage(activeUri) })
        val oldTime = NOW - 48L * 60 * 60 * 1000
        File(active.file.parentFile, ".lease").setLastModified(oldTime)

        val concurrent = AttachmentIntake(source, cacheDir, PACKAGE_NAME) { NOW }
        try {
            assertTrue(active.file.exists())
        } finally {
            concurrent.close()
        }
    }

    @Test
    fun startupSweepPrunesAtMost32StaleMarkedSessions() = withHarness {
        val oldTime = NOW - 48L * 60 * 60 * 1000
        repeat(33) {
            val directory = File(cacheDir.resolve("ask-grace-attachments"), "session-${UUID.randomUUID()}")
            assertTrue(directory.mkdir())
            File(directory, ".lease").apply { writeText(""); setLastModified(oldTime) }
            File(directory, "stage-${UUID.randomUUID()}.bin").writeText("orphan")
        }
        val unmarked = File(cacheDir.resolve("ask-grace-attachments"), "session-${UUID.randomUUID()}").apply { mkdir() }
        File(unmarked, "stage-${UUID.randomUUID()}.bin").writeText("unmarked")
        val fresh = File(cacheDir.resolve("ask-grace-attachments"), "session-${UUID.randomUUID()}").apply { mkdir() }
        File(fresh, ".lease").apply { writeText(""); setLastModified(NOW - 23L * 60 * 60 * 1000) }
        File(fresh, "stage-${UUID.randomUUID()}.bin").writeText("fresh")
        val boundary = File(cacheDir.resolve("ask-grace-attachments"), "session-${UUID.randomUUID()}").apply { mkdir() }
        File(boundary, ".lease").apply { writeText(""); setLastModified(NOW - 24L * 60 * 60 * 1000) }
        File(boundary, "stage-${UUID.randomUUID()}.bin").writeText("boundary")

        val concurrent = AttachmentIntake(source, cacheDir, PACKAGE_NAME) { NOW }
        try {
            val root = cacheDir.resolve("ask-grace-attachments")
            val remainingStale = root.listFiles().orEmpty().filter { directory ->
                File(directory, ".lease").takeIf(File::isFile)?.lastModified()?.let { NOW - it > 24L * 60 * 60 * 1000 } == true
            }
            assertTrue("Expected 1-33 stale sessions after a 32-item sweep, got ${remainingStale.size}", remainingStale.size in 1..33)
            assertTrue(unmarked.exists())
            assertTrue(fresh.exists())
            assertTrue(boundary.exists())
        } finally {
            concurrent.close()
        }
    }

    private fun staged(result: AttachmentIntakeResult): StagedAttachment = when (result) {
        is AttachmentIntakeResult.Staged -> result.attachment
        is AttachmentIntakeResult.Rejected -> throw AssertionError("Expected staged item, got ${result.reason}")
    }

    private fun assertRejected(result: AttachmentIntakeResult, expected: AttachmentIntakeFailure) {
        assertTrue("Expected $expected, got $result", result is AttachmentIntakeResult.Rejected)
        assertEquals(expected, (result as AttachmentIntakeResult.Rejected).reason)
    }

    private fun sessionStageFiles(): List<File> {
        val directory = intake.active?.file?.parentFile ?: run {
            cacheDir.resolve("ask-grace-attachments").listFiles().orEmpty()
                .firstOrNull { it.name.startsWith("session-") && File(it, ".lease").exists() }
        }
        return directory?.listFiles().orEmpty().filter { it.name.startsWith("stage-") }
    }

    private fun withHarness(block: AttachmentIntakeTest.() -> Unit) {
        val cacheDir = Files.createTempDirectory("attachment-intake-test").toFile()
        val source = FakeContentSource()
        val intake = AttachmentIntake(source, cacheDir, PACKAGE_NAME) { NOW }
        try {
            this.cacheDir = cacheDir
            this.source = source
            this.intake = intake
            block()
        } finally {
            intake.close()
            cacheDir.deleteRecursively()
        }
    }

    private lateinit var cacheDir: File
    private lateinit var source: FakeContentSource
    private lateinit var intake: AttachmentIntake

    private class FakeContentSource : AttachmentContentSource {
        private data class Entry(
            val name: String?,
            val type: String?,
            val open: () -> InputStream,
        )

        private val entries = mutableMapOf<String, Entry>()
        var providerCalls = 0
            private set

        fun add(uri: String, name: String?, type: String?, bytes: ByteArray) =
            add(uri, name, type) { ByteArrayInputStream(bytes) }

        fun add(uri: String, name: String?, type: String?, open: () -> InputStream) {
            entries[uri] = Entry(name, type, open)
        }

        override fun getType(uri: String): String? {
            providerCalls++
            return entries[uri]?.type
        }

        override fun getDisplayName(uri: String): String? {
            providerCalls++
            return entries[uri]?.name
        }

        override fun open(uri: String): InputStream? {
            providerCalls++
            return entries[uri]?.open?.invoke()
        }
    }

    private class CountingInputStream(
        private val totalBytes: Long,
        private val prefix: ByteArray = byteArrayOf(),
    ) : InputStream() {
        var bytesRead = 0L
            private set

        override fun read(): Int {
            if (bytesRead >= totalBytes) return -1
            val value = if (bytesRead < prefix.size) prefix[bytesRead.toInt()].toInt() and 0xff else 0
            bytesRead++
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (bytesRead >= totalBytes) return -1
            val count = minOf(length.toLong(), totalBytes - bytesRead).toInt()
            repeat(count) { i ->
                val position = bytesRead + i
                buffer[offset + i] = if (position < prefix.size) prefix[position.toInt()] else 0
            }
            bytesRead += count
            return count
        }
    }

    private class FailsAfterPrefix(private val prefix: ByteArray) : InputStream() {
        private var position = 0

        override fun read(): Int {
            if (position >= prefix.size) throw IOException("provider failed")
            return prefix[position++].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= prefix.size) throw IOException("provider failed")
            val count = minOf(length, prefix.size - position)
            prefix.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }
    }

    private class BlockingInputStream(
        private val prefix: ByteArray,
        private val enteredRead: CountDownLatch,
    ) : InputStream() {
        private var position = 0
        private val released = CountDownLatch(1)

        override fun read(): Int {
            if (position < prefix.size) return prefix[position++].toInt() and 0xff
            enteredRead.countDown()
            try {
                released.await()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("cancelled", e)
            }
            return -1
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position < prefix.size) {
                val count = minOf(length, prefix.size - position)
                prefix.copyInto(buffer, offset, position, position + count)
                position += count
                return count
            }
            enteredRead.countDown()
            try {
                released.await()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("cancelled", e)
            }
            return -1
        }

        override fun close() {
            released.countDown()
        }
    }

    companion object {
        private const val PACKAGE_NAME = "com.galaxyrio.gracelauncher"
        private const val NOW = 1_800_000_000_000L
        private fun pngHeader() = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        private fun webpHeader() = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50)
        private fun zipHeader() = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)
    }
}
