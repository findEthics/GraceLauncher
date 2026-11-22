package com.galaxyrio.gracelauncher.platform

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.EmptyCoroutineContext

internal data class SelectedNote(val id: Long, val title: String)
internal data class NotesResult(val status: NotesStatus, val bundle: Bundle? = null)

internal object NotesCaptureContract {
    const val AUTHORITY = "com.example.notes.capture"
    val URI: Uri by lazy { Uri.parse("content://$AUTHORITY") }

    @Suppress("DEPRECATION")
    fun verify(context: Context): NotesStatus {
        return try {
            val pm = context.packageManager
            val provider = pm.resolveContentProvider(AUTHORITY, 0)
                ?: return NotesStatus.NOT_INSTALLED
            if (provider.packageName != "com.example.notes") return NotesStatus.NOT_VERIFIED
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                val signing = pm.getPackageInfo(provider.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                    ?: return NotesStatus.NOT_VERIFIED
                if (signing.hasMultipleSigners()) return NotesStatus.NOT_VERIFIED
                signing.apkContentsSigners
            } else pm.getPackageInfo(provider.packageName, PackageManager.GET_SIGNATURES).signatures
            notesProviderVerdict(provider.packageName, signatures.orEmpty().map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
            })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { NotesStatus.NOT_VERIFIED }
    }

    suspend fun call(context: Context, method: String, arg: String? = null, extras: Bundle? = null): NotesResult =
        withTimeoutOrNull(5_000) {
            // Binder calls cannot be interrupted; detach the wait on timeout, never retry the IPC.
            suspendCancellableCoroutine { continuation ->
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
                    if (!continuation.isActive) return@Runnable
                    continuation.resumeWith(runCatching {
                        try {
                            val verdict = verify(context)
                            if (verdict != NotesStatus.OK) return@runCatching NotesResult(verdict)
                            if (!continuation.isActive) return@Runnable
                            val result = context.contentResolver.call(URI, method, arg, extras)
                            NotesResult(notesResponseStatus(method, result?.getBoolean("ok")), result)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: UnsupportedOperationException) {
                            NotesResult(if (method == "list_tasks" || method == "search_notes") NotesStatus.UNSUPPORTED else NotesStatus.FAILED)
                        } catch (_: Exception) { NotesResult(NotesStatus.FAILED) }
                    })
                })
            }
        } ?: NotesResult(NotesStatus.FAILED)

    suspend fun listNotes(context: Context, query: String?, onFailure: (NotesStatus) -> Unit = {}): List<SelectedNote>? {
        val result = call(context, "list_notes", query, Bundle().apply { putInt("limit", 20) })
        if (result.status != NotesStatus.OK) { onFailure(result.status); return null }
        return try {
            val bundle = requireNotNull(result.bundle)
            val ids = requireNotNull(bundle.getLongArray("ids"))
            val titles = requireNotNull(bundle.getStringArrayList("titles"))
            require(ids.size == titles.size)
            ids.indices.map { SelectedNote(ids[it], titles[it]) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { onFailure(NotesStatus.FAILED); null }
    }

    suspend fun save(context: Context, text: String, todo: Boolean, noteId: Long?, onFailure: (NotesStatus) -> Unit = {}): Boolean {
        val method = if (todo) "insert_task" else if (noteId == null) "create_note" else "append_note"
        val extras = Bundle().apply {
            putString("text", text)
            if (noteId != null) putLong("id", noteId)
        }
        val result = call(context, method, extras = extras)
        if (result.status != NotesStatus.OK) onFailure(result.status)
        return result.status == NotesStatus.OK
    }
}
