package com.galaxyrio.gracelauncher.assistant

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URI
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class AttachmentKind { JPEG, PNG, WEBP, PDF, DOCX, TXT, MARKDOWN }

enum class AttachmentIntakeFailure {
    INVALID_URI,
    PRIVATE_URI,
    UNSUPPORTED,
    TYPE_MISMATCH,
    CORRUPT,
    TOO_LARGE,
    UNREADABLE,
    STORAGE,
    CLOSED,
    SUPERSEDED,
}

sealed interface AttachmentIntakeResult {
    data class Staged(val attachment: StagedAttachment) : AttachmentIntakeResult
    data class Rejected(val reason: AttachmentIntakeFailure) : AttachmentIntakeResult
}

class StagedAttachment internal constructor(
    val kind: AttachmentKind,
    val sizeBytes: Long,
    internal val file: File,
    val displayName: String? = null,
)

private const val MAX_ATTACHMENT_DISPLAY_NAME_CHARS = 160
private val ATTACHMENT_URI_NAME = Regex("(?i)^[a-z][a-z0-9+.-]*:")
private val OPAQUE_ATTACHMENT_NAME = Regex("(?i)^(?:[0-9a-f]{32,}|[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}|[0-9]{16,})$")

/** Provider metadata is untrusted; keep only a short filename-like label, never a URI or opaque ID. */
internal fun sanitizeAttachmentDisplayName(value: String?): String? {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() && it.length <= 4096 } ?: return null
    if (ATTACHMENT_URI_NAME.containsMatchIn(raw)) return null
    val leaf = raw.substringAfterLast('/').substringAfterLast('\\').trim()
    val clean = buildString {
        for (char in leaf) {
            if (char.isISOControl() || Character.getType(char) == Character.FORMAT.toInt()) append(' ')
            else append(char)
        }
    }.trim().take(MAX_ATTACHMENT_DISPLAY_NAME_CHARS).trim()
    return clean.takeIf {
        it.isNotEmpty() && it != "." && it != ".." && !ATTACHMENT_URI_NAME.containsMatchIn(it) &&
            !OPAQUE_ATTACHMENT_NAME.matches(it)
    }
}

internal interface AttachmentContentSource {
    fun getType(uri: String): String?
    fun getDisplayName(uri: String): String?
    fun open(uri: String): InputStream?
}

/** Owns one staged attachment and one temporary replacement within an app-private cache session. */
class AttachmentIntake internal constructor(
    private val source: AttachmentContentSource,
    cacheDirectory: File,
    private val packageName: String,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : Closeable {
    constructor(context: Context) : this(
        UnusedAttachmentSource,
        context.cacheDir,
        context.packageName,
    ) {
        providerWorker = androidAttachmentProviderWorker(context.applicationContext)
    }

    private var providerWorker: AttachmentProviderWorker? = null
    private var providerCall: AttachmentProviderWorker.Call? = null

    internal constructor(worker: AttachmentProviderWorker, cacheDirectory: File, packageName: String) :
        this(UnusedAttachmentSource, cacheDirectory, packageName) {
        providerWorker = worker
    }

    private val cacheRoot = File(cacheDirectory, CACHE_DIRECTORY)
    private val stateLock = Any()
    private val stageMutex = Mutex()

    @Volatile private var closed = false
    private var generation = 0L
    private var activeAttachment: StagedAttachment? = null
    private var candidateFile: File? = null
    private var currentInput: InputStream? = null
    private var currentOutput: OutputStream? = null
    private var sessionDirectory: File? = null
    private var leaseHandle: RandomAccessFile? = null
    private var leaseLock: FileLock? = null
    private val storageReady = createSession()

    val active: StagedAttachment?
        get() = synchronized(stateLock) { activeAttachment }

    /** Reads only a granted content URI. The URI, metadata, and bytes are never persisted or logged. */
    suspend fun stage(uri: String): AttachmentIntakeResult {
        val request = beginReplacement() ?: return rejected(AttachmentIntakeFailure.CLOSED)
        return try {
            stageMutex.withLock {
                if (!isCurrent(request)) return@withLock rejected(currentFailure(request))
                stageLocked(uri, request)
            }
        } catch (e: CancellationException) {
            invalidate(request)
            throw e
        } finally {
            finishRequest(request)
        }
    }

    /** Removes the active item and invalidates any replacement currently being read. */
    fun remove() {
        val resources = synchronized(stateLock) {
            if (closed) return
            generation++
            detachInProgress() + listOfNotNull(activeAttachment?.file).also { activeAttachment = null }
        }
        closeAndDelete(resources)
    }

    /** Deletes all files owned by this intake session; callers must close it when chat state is disposed. */
    override fun close() {
        val resources = synchronized(stateLock) {
            if (closed) return
            closed = true
            generation++
            detachInProgress() + listOfNotNull(activeAttachment?.file).also { activeAttachment = null }
        }
        closeAndDelete(resources)
        releaseSession()
    }

    private suspend fun stageLocked(uri: String, request: Long): AttachmentIntakeResult {
        validateUri(uri)?.let { return rejected(it) }
        if (!storageReady) return rejected(AttachmentIntakeFailure.STORAGE)
        val candidate = createCandidate(request) ?: return rejected(currentFailure(request, AttachmentIntakeFailure.STORAGE))
        var committed = false
        try {
            val worker = providerWorker
            val stagedData = if (worker == null) {
                copyProvider(uri, request) { FileOutputStream(candidate, false) }
            } else {
                val call = worker.newCall()
                synchronized(stateLock) {
                    ensureCurrent(request)
                    providerCall = call
                }
                try {
                    when (val result = call.copy(uri, candidate)) {
                        is ProviderCopyResult.Copied -> StagedData(result.kind, result.size, result.displayName)
                        is ProviderCopyResult.Failed -> throw IntakeRejected(result.reason)
                    }
                } finally {
                    call.close()
                    synchronized(stateLock) { if (providerCall === call) providerCall = null }
                }
            }
            val item = StagedAttachment(stagedData.kind, stagedData.sizeBytes, candidate, stagedData.displayName)
            val result = commit(request, candidate, item)
            committed = result is AttachmentIntakeResult.Staged
            return result
        } catch (e: IntakeRejected) {
            return rejected(currentFailure(request, e.reason))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return rejected(currentFailure(request, AttachmentIntakeFailure.UNREADABLE))
        } finally {
            if (!committed) deleteOwnedStageFile(candidate)
            clearCandidate(request, candidate)
        }
    }

    /** Only the dedicated provider process uses this entry point with the real resolver. */
    internal suspend fun copyProviderTo(uri: String, output: () -> OutputStream): ProviderCopyResult {
        return try {
            validateUri(uri)?.let { return ProviderCopyResult.Failed(it) }
            val request = beginReplacement() ?: return ProviderCopyResult.Failed(AttachmentIntakeFailure.CLOSED)
            val data = copyProvider(uri, request, output)
            ProviderCopyResult.Copied(data.kind, data.sizeBytes, data.displayName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IntakeRejected) {
            ProviderCopyResult.Failed(e.reason)
        } catch (_: Exception) {
            ProviderCopyResult.Failed(AttachmentIntakeFailure.UNREADABLE)
        }
    }

    private suspend fun copyProvider(uri: String, request: Long, output: () -> OutputStream): StagedData {
        val (mime, name) = readHints(uri)
        val hints = when (val result = resolveHints(mime, name)) {
            is HintResolution.Accepted -> result.value
            is HintResolution.Rejected -> throw IntakeRejected(result.reason)
        }
        val input = openInput(uri, request) ?: throw IntakeRejected(AttachmentIntakeFailure.UNREADABLE)
        return input.use { readAndCopy(it, request, hints, output).copy(displayName = sanitizeAttachmentDisplayName(name)) }
    }

    private suspend fun readHints(uri: String): Pair<String?, String?> {
        val context = currentCoroutineContext()
        return withContext(Dispatchers.IO) {
            runInterruptible {
                context.ensureActive()
                val type = try {
                    source.getType(uri)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                context.ensureActive()
                val name = try {
                    source.getDisplayName(uri)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                type to name
            }
        }
    }

    private suspend fun openInput(uri: String, request: Long): InputStream? {
        val input = try {
            withContext(Dispatchers.IO) {
                runInterruptible {
                    ensureCurrent(request)
                    source.open(uri)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw IntakeRejected(AttachmentIntakeFailure.UNREADABLE)
        } ?: return null

        val registered = synchronized(stateLock) {
            if (closed || request != generation) false else {
                currentInput = input
                true
            }
        }
        if (!registered) {
            closeQuietly(input)
            throw IntakeRejected(currentFailure(request))
        }
        return input
    }

    private suspend fun readAndCopy(
        input: InputStream,
        request: Long,
        hints: ResolvedHints,
        openOutput: () -> OutputStream,
    ): StagedData {
        val context = currentCoroutineContext()
        try {
            val prefix = withContext(Dispatchers.IO) {
                runInterruptible {
                    val bytes = ByteArray(SNIFF_BYTES)
                    var count = 0
                    while (count < bytes.size) {
                        context.ensureActive()
                        ensureCurrent(request)
                        val read = readProvider(input, bytes, count, bytes.size - count)
                        if (read < 0) break
                        if (read == 0) {
                            val one = readProviderByte(input)
                            if (one < 0) break
                            bytes[count++] = one.toByte()
                        } else {
                            count += read
                        }
                    }
                    bytes.copyOf(count)
                }
            }
            context.ensureActive()
            ensureCurrent(request)
            val kind = resolveContentKind(prefix, hints)
            val limit = if (kind == AttachmentKind.TXT || kind == AttachmentKind.MARKDOWN) TEXT_LIMIT_BYTES else BINARY_LIMIT_BYTES
            val output = try {
                withContext(Dispatchers.IO) { runInterruptible { openOutput() } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw IntakeRejected(AttachmentIntakeFailure.STORAGE)
            }
            val registered = synchronized(stateLock) {
                if (closed || request != generation) false else {
                    currentOutput = output
                    true
                }
            }
            if (!registered) {
                closeQuietly(output)
                throw IntakeRejected(currentFailure(request))
            }

            val size = try {
                withContext(Dispatchers.IO) {
                    runInterruptible {
                        output.use { sink ->
                            var total = prefix.size.toLong()
                            if (total > limit) throw IntakeRejected(AttachmentIntakeFailure.TOO_LARGE)
                            if (prefix.isNotEmpty()) writeStorage(sink, prefix)
                            val buffer = ByteArray(COPY_BUFFER_BYTES)
                            while (true) {
                                context.ensureActive()
                                ensureCurrent(request)
                                val requested = minOf(buffer.size.toLong(), limit + 1 - total).toInt()
                                val read = readProvider(input, buffer, 0, requested)
                                if (read < 0) break
                                if (read == 0) {
                                    val one = readProviderByte(input)
                                    if (one < 0) break
                                    total++
                                    if (total > limit) throw IntakeRejected(AttachmentIntakeFailure.TOO_LARGE)
                                    writeStorageByte(sink, one)
                                } else {
                                    total += read
                                    if (total > limit) throw IntakeRejected(AttachmentIntakeFailure.TOO_LARGE)
                                    writeStorage(sink, buffer, read)
                                }
                            }
                            try {
                                sink.flush()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                throw IntakeRejected(AttachmentIntakeFailure.STORAGE)
                            }
                            total
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IntakeRejected) {
                throw e
            } catch (_: Exception) {
                throw IntakeRejected(AttachmentIntakeFailure.STORAGE)
            } finally {
                synchronized(stateLock) {
                    if (currentOutput === output) currentOutput = null
                }
            }
            return StagedData(kind, size)
        } finally {
            synchronized(stateLock) {
                if (currentInput === input) currentInput = null
            }
        }
    }

    private fun commit(request: Long, candidate: File, item: StagedAttachment): AttachmentIntakeResult = synchronized(stateLock) {
        if (closed) return@synchronized rejected(AttachmentIntakeFailure.CLOSED)
        if (request != generation) return@synchronized rejected(AttachmentIntakeFailure.SUPERSEDED)
        val old = activeAttachment
        if (old != null && !deleteOwnedStageFile(old.file)) return@synchronized rejected(AttachmentIntakeFailure.STORAGE)
        if (candidateFile != candidate) return@synchronized rejected(AttachmentIntakeFailure.SUPERSEDED)
        activeAttachment = item
        candidateFile = null
        AttachmentIntakeResult.Staged(item)
    }

    private fun beginReplacement(): Long? {
        val (request, oldResources) = synchronized(stateLock) {
            if (closed) return null
            generation++
            generation to detachInProgress()
        }
        closeAndDelete(oldResources)
        return request
    }

    private fun createCandidate(request: Long): File? = synchronized(stateLock) {
        if (closed || request != generation || !storageReady) return@synchronized null
        val directory = sessionDirectory ?: return@synchronized null
        try {
            val file = File(directory, "stage-${UUID.randomUUID()}.bin")
            if (!file.createNewFile()) return@synchronized null
            candidateFile = file
            file
        } catch (_: Exception) {
            null
        }
    }

    private fun clearCandidate(request: Long, candidate: File) {
        synchronized(stateLock) {
            if (request == generation && candidateFile == candidate) candidateFile = null
        }
    }

    private fun finishRequest(request: Long) {
        val files = synchronized(stateLock) {
            if (candidateFile == null || request != generation) emptyList()
            else listOfNotNull(candidateFile).also { candidateFile = null }
        }
        files.forEach(::deleteOwnedStageFile)
    }

    private fun invalidate(request: Long) {
        val resources = synchronized(stateLock) {
            if (request != generation || closed) return
            generation++
            detachInProgress()
        }
        closeAndDelete(resources)
    }

    private fun detachInProgress(): List<File> {
        providerCall?.close()
        providerCall = null
        val files = listOfNotNull(candidateFile)
        candidateFile = null
        currentInput?.let(::closeQuietly)
        currentInput = null
        currentOutput?.let(::closeQuietly)
        currentOutput = null
        return files
    }

    private fun closeAndDelete(files: List<File>) {
        files.forEach(::deleteOwnedStageFile)
    }

    private fun isCurrent(request: Long): Boolean = synchronized(stateLock) { !closed && request == generation }

    private fun currentFailure(request: Long, fallback: AttachmentIntakeFailure = AttachmentIntakeFailure.SUPERSEDED): AttachmentIntakeFailure = synchronized(stateLock) {
        when {
            closed -> AttachmentIntakeFailure.CLOSED
            request != generation -> AttachmentIntakeFailure.SUPERSEDED
            else -> fallback
        }
    }

    private fun ensureCurrent(request: Long) {
        val failure = synchronized(stateLock) {
            when {
                closed -> AttachmentIntakeFailure.CLOSED
                request != generation -> AttachmentIntakeFailure.SUPERSEDED
                else -> null
            }
        }
        if (failure != null) throw IntakeRejected(failure)
    }

    private fun validateUri(value: String): AttachmentIntakeFailure? {
        if (value.length > 8192) return AttachmentIntakeFailure.INVALID_URI
        val uri = try {
            URI(value)
        } catch (_: Exception) {
            return AttachmentIntakeFailure.INVALID_URI
        }
        if (!uri.scheme.equals("content", ignoreCase = true) || uri.rawUserInfo != null || uri.port != -1) {
            return AttachmentIntakeFailure.INVALID_URI
        }
        val authority = uri.rawAuthority ?: return AttachmentIntakeFailure.INVALID_URI
        if (authority.isBlank() || !AUTHORITY_PATTERN.matches(authority)) return AttachmentIntakeFailure.INVALID_URI
        val normalized = authority.lowercase(Locale.ROOT)
        val own = packageName.lowercase(Locale.ROOT)
        return if (normalized == own || normalized.startsWith("$own.")) AttachmentIntakeFailure.PRIVATE_URI else null
    }

    private fun resolveHints(mime: String?, name: String?): HintResolution {
        val mimeHint = mimeHint(mime)
        val extensionHint = extensionHint(name)
        if (mimeHint == Hint.UNSUPPORTED || extensionHint == Hint.UNSUPPORTED) {
            return HintResolution.Rejected(AttachmentIntakeFailure.UNSUPPORTED)
        }
        if (mimeHint != null && extensionHint != null && !compatible(mimeHint, extensionHint)) {
            return HintResolution.Rejected(AttachmentIntakeFailure.TYPE_MISMATCH)
        }
        val kind = when {
            extensionHint?.kind() != null -> extensionHint.kind()
            mimeHint?.kind() != null -> mimeHint.kind()
            mimeHint == Hint.PLAIN_TEXT -> AttachmentKind.TXT
            else -> null
        }
        return HintResolution.Accepted(
            ResolvedHints(
                kind = kind,
                docxEligible = mimeHint == Hint.DOCX || extensionHint == Hint.DOCX,
                zipHint = mimeHint == Hint.ZIP || extensionHint == Hint.ZIP,
            ),
        )
    }

    private fun resolveContentKind(prefix: ByteArray, hints: ResolvedHints): AttachmentKind {
        val detected = sniff(prefix)
        if (detected == AttachmentKind.DOCX) {
            if (!hints.docxEligible) throw IntakeRejected(AttachmentIntakeFailure.UNSUPPORTED)
            if (hints.kind != null && hints.kind != AttachmentKind.DOCX) throw IntakeRejected(AttachmentIntakeFailure.CORRUPT)
            return AttachmentKind.DOCX
        }
        if (detected != null) {
            if (hints.zipHint || (hints.kind != null && hints.kind != detected)) {
                throw IntakeRejected(AttachmentIntakeFailure.CORRUPT)
            }
            return detected
        }
        if (hints.zipHint || (hints.kind != null && hints.kind in BINARY_KINDS)) throw IntakeRejected(AttachmentIntakeFailure.CORRUPT)
        return hints.kind ?: throw IntakeRejected(AttachmentIntakeFailure.UNSUPPORTED)
    }

    private fun mimeHint(value: String?): Hint? {
        val type = value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: return null
        return when (type) {
            "image/jpeg", "image/jpg", "image/pjpeg" -> Hint.JPEG
            "image/png" -> Hint.PNG
            "image/webp" -> Hint.WEBP
            "application/pdf", "application/x-pdf" -> Hint.PDF
            DOCX_MIME -> Hint.DOCX
            "text/markdown", "text/x-markdown" -> Hint.MARKDOWN
            "text/plain" -> Hint.PLAIN_TEXT
            "application/zip", "application/x-zip-compressed" -> Hint.ZIP
            "application/octet-stream", "binary/octet-stream", "application/x-octet-stream" -> Hint.GENERIC
            "text/html", "text/csv", "application/json", "application/xml", "application/msword",
            "application/rtf", "application/vnd.oasis.opendocument.text" -> Hint.UNSUPPORTED
            else -> if (type.startsWith("image/")) Hint.UNSUPPORTED else null
        }
    }

    private fun extensionHint(name: String?): Hint? {
        val leaf = name?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
        val extension = leaf.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
        return when (extension) {
            "jpg", "jpeg" -> Hint.JPEG
            "png" -> Hint.PNG
            "webp" -> Hint.WEBP
            "pdf" -> Hint.PDF
            "docx" -> Hint.DOCX
            "txt" -> Hint.TXT
            "md", "markdown" -> Hint.MARKDOWN
            "zip" -> Hint.ZIP
            "gif", "bmp", "heic", "heif", "avif", "tif", "tiff", "svg", "html", "htm", "csv", "json", "xml", "rtf", "doc", "odt" -> Hint.UNSUPPORTED
            else -> null
        }
    }

    private fun compatible(mime: Hint, extension: Hint): Boolean = when (mime) {
        Hint.GENERIC -> true
        Hint.PLAIN_TEXT -> extension == Hint.TXT || extension == Hint.MARKDOWN
        Hint.ZIP -> extension == Hint.DOCX || extension == Hint.ZIP
        else -> mime == extension
    }

    private fun Hint.kind(): AttachmentKind? = when (this) {
        Hint.JPEG -> AttachmentKind.JPEG
        Hint.PNG -> AttachmentKind.PNG
        Hint.WEBP -> AttachmentKind.WEBP
        Hint.PDF -> AttachmentKind.PDF
        Hint.DOCX -> AttachmentKind.DOCX
        Hint.TXT -> AttachmentKind.TXT
        Hint.MARKDOWN -> AttachmentKind.MARKDOWN
        else -> null
    }

    private fun readProvider(input: InputStream, bytes: ByteArray, offset: Int, length: Int): Int = try {
        input.read(bytes, offset, length)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        throw IntakeRejected(AttachmentIntakeFailure.UNREADABLE)
    }

    private fun readProviderByte(input: InputStream): Int = try {
        input.read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        throw IntakeRejected(AttachmentIntakeFailure.UNREADABLE)
    }

    private fun writeStorage(output: OutputStream, bytes: ByteArray, length: Int = bytes.size) {
        try {
            output.write(bytes, 0, length)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw IntakeRejected(AttachmentIntakeFailure.STORAGE)
        }
    }

    private fun writeStorageByte(output: OutputStream, value: Int) {
        try {
            output.write(value)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw IntakeRejected(AttachmentIntakeFailure.STORAGE)
        }
    }

    private fun createSession(): Boolean {
        var created: File? = null
        var opened: RandomAccessFile? = null
        var acquired: FileLock? = null
        return try {
            if (!cacheRoot.exists() && !cacheRoot.mkdirs()) return false
            if (!cacheRoot.isDirectory || cacheRoot.canonicalFile.parentFile != cacheRoot.parentFile.canonicalFile) return false
            sweepStaleSessions(cacheRoot, nowMillis())
            val directory = File(cacheRoot, "$SESSION_PREFIX${UUID.randomUUID()}")
            if (!directory.mkdir()) return false
            created = directory
            val lease = File(directory, LEASE_FILE)
            val handle = RandomAccessFile(lease, "rw")
            opened = handle
            val lock = handle.channel.tryLock() ?: throw IOException("session lock unavailable")
            acquired = lock
            lease.setLastModified(nowMillis())
            sessionDirectory = directory
            leaseHandle = handle
            leaseLock = lock
            true
        } catch (_: Exception) {
            closeQuietly(acquired)
            closeQuietly(opened)
            created?.let { cleanupOwnedSession(it, cacheRoot) }
            false
        }
    }

    private fun sweepStaleSessions(root: File, now: Long) {
        val directories = root.listFiles().orEmpty().filter { SESSION_PATTERN.matches(it.name) }.sortedBy { it.name }
        var staleScanned = 0
        for (directory in directories) {
            if (staleScanned >= MAX_STALE_SESSIONS_PER_SWEEP) break
            if (!isDirectChild(directory, root) || !directory.isDirectory) continue
            val lease = File(directory, LEASE_FILE)
            if (!isDirectChild(lease, directory) || !lease.isFile || now - lease.lastModified() <= ORPHAN_AGE_MILLIS) continue
            val handle = try {
                RandomAccessFile(lease, "rw")
            } catch (_: Exception) {
                continue
            }
            val lock = try {
                handle.channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (_: Exception) {
                null
            }
            if (lock == null) {
                closeQuietly(handle)
                continue
            }
            try {
                if (now - lease.lastModified() > ORPHAN_AGE_MILLIS) {
                    staleScanned++
                    cleanupOwnedSession(directory, root)
                }
            } finally {
                closeQuietly(lock)
                closeQuietly(handle)
            }
        }
    }

    private fun cleanupOwnedSession(directory: File, root: File) {
        if (!isDirectChild(directory, root) || !directory.isDirectory) return
        for (child in directory.listFiles().orEmpty()) {
            if (child.name == LEASE_FILE || STAGE_FILE_PATTERN.matches(child.name)) {
                if (isDirectChild(child, directory)) child.delete()
            }
        }
        directory.delete()
    }

    private fun releaseSession() {
        val directory = synchronized(stateLock) {
            val old = sessionDirectory
            sessionDirectory = null
            closeQuietly(leaseLock)
            leaseLock = null
            closeQuietly(leaseHandle)
            leaseHandle = null
            old
        }
        if (directory != null) cleanupOwnedSession(directory, cacheRoot)
    }

    private fun deleteOwnedStageFile(file: File): Boolean {
        if (!STAGE_FILE_PATTERN.matches(file.name)) return false
        val directory = sessionDirectory ?: return false
        if (!isDirectChild(file, directory)) return false
        return !file.exists() || file.delete()
    }

    private fun isDirectChild(file: File, directory: File): Boolean = try {
        file.canonicalFile.parentFile == directory.canonicalFile
    } catch (_: Exception) {
        false
    }

    private fun rejected(reason: AttachmentIntakeFailure) = AttachmentIntakeResult.Rejected(reason)

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
            // Cleanup is best effort; the marked session remains eligible for a later stale sweep.
        }
    }

    private fun closeQuietly(lock: FileLock?) {
        try {
            lock?.release()
        } catch (_: Exception) {
        }
    }

    private data class StagedData(val kind: AttachmentKind, val sizeBytes: Long, val displayName: String? = null)
    private data class ResolvedHints(val kind: AttachmentKind?, val docxEligible: Boolean, val zipHint: Boolean)

    private sealed interface HintResolution {
        data class Accepted(val value: ResolvedHints) : HintResolution
        data class Rejected(val reason: AttachmentIntakeFailure) : HintResolution
    }

    private enum class Hint { JPEG, PNG, WEBP, PDF, DOCX, TXT, MARKDOWN, PLAIN_TEXT, ZIP, GENERIC, UNSUPPORTED }

    private class IntakeRejected(val reason: AttachmentIntakeFailure) : Exception()

    companion object {
        const val BINARY_LIMIT_BYTES = 20L * 1024 * 1024
        const val TEXT_LIMIT_BYTES = 1L * 1024 * 1024

        private const val CACHE_DIRECTORY = "ask-grace-attachments"
        private const val SESSION_PREFIX = "session-"
        private const val LEASE_FILE = ".lease"
        private const val SNIFF_BYTES = 12
        private const val COPY_BUFFER_BYTES = 8 * 1024
        private const val MAX_STALE_SESSIONS_PER_SWEEP = 32
        private const val ORPHAN_AGE_MILLIS = 24L * 60 * 60 * 1000
        private const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        private val AUTHORITY_PATTERN = Regex("[A-Za-z0-9._-]+")
        private val SESSION_PATTERN = Regex("session-[0-9a-fA-F-]{36}")
        private val STAGE_FILE_PATTERN = Regex("stage-[0-9a-fA-F-]{36}\\.bin")
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        private val RIFF_SIGNATURE = byteArrayOf(0x52, 0x49, 0x46, 0x46)
        private val WEBP_SIGNATURE = byteArrayOf(0x57, 0x45, 0x42, 0x50)
        private val PDF_SIGNATURE = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2d)
        private val ZIP_SIGNATURES = listOf(
            byteArrayOf(0x50, 0x4b, 0x03, 0x04),
            byteArrayOf(0x50, 0x4b, 0x05, 0x06),
            byteArrayOf(0x50, 0x4b, 0x07, 0x08),
        )
        private val BINARY_KINDS = setOf(AttachmentKind.JPEG, AttachmentKind.PNG, AttachmentKind.WEBP, AttachmentKind.PDF, AttachmentKind.DOCX)

        private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && copyOfRange(0, prefix.size).contentEquals(prefix)

        private fun rejected(reason: AttachmentIntakeFailure) = AttachmentIntakeResult.Rejected(reason)

        private fun sniff(bytes: ByteArray): AttachmentKind? = when {
            bytes.startsWith(PNG_SIGNATURE) -> AttachmentKind.PNG
            bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> AttachmentKind.JPEG
            bytes.size >= 12 && bytes.startsWith(RIFF_SIGNATURE) && bytes.copyOfRange(8, 12).contentEquals(WEBP_SIGNATURE) -> AttachmentKind.WEBP
            bytes.startsWith(PDF_SIGNATURE) -> AttachmentKind.PDF
            ZIP_SIGNATURES.any { signature -> bytes.startsWith(signature) } -> AttachmentKind.DOCX
            else -> null
        }
    }
}

private object UnusedAttachmentSource : AttachmentContentSource {
    override fun getType(uri: String): String? = error("Provider worker required")
    override fun getDisplayName(uri: String): String? = error("Provider worker required")
    override fun open(uri: String): InputStream? = error("Provider worker required")
}
