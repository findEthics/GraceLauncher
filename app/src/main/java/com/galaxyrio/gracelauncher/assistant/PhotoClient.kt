package com.galaxyrio.gracelauncher.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import com.galaxyrio.gracelauncher.BuildConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal class PhotoClient(private val context: Context) {
    private val uri = Uri.parse("content://app.lumen.photos")
    @Suppress("DEPRECATION")
    private fun trust(): String? = try {
        val pm = context.packageManager
        val provider = pm.resolveContentProvider("app.lumen.photos", 0)
        if (provider == null) "absent" else {
            val info = pm.getPackageInfo(provider.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signers = info.signingInfo?.apkContentsSigners?.map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
            }
            if (PhotoWire.trusted(provider.packageName, signers, BuildConfig.DEBUG)) null else "untrusted"
        }
    } catch (_: Exception) { "untrusted" }

    /** A timed-out Binder can remain blocked: bounded daemon workers, no retry or main-thread wait. */
    suspend fun search(id: Long, query: String): PhotoReply = withTimeout(12_000L) {
        suspendCancellableCoroutine { continuation ->
            try {
                val future = workers.submit {
                    val result = runCatching {
                        trust()?.let { return@runCatching PhotoReply(it) }
                        if (query.trim().length !in 1..200) return@runCatching PhotoReply("invalid_request")
                        val extras = Bundle().apply { putInt("v", 1); putLong("request_id", id); putString("q", query.trim()); putInt("limit", 12) }
                        val bundle = context.contentResolver.call(uri, "search", null, extras) ?: return@runCatching PhotoReply("failure")
                        parse(bundle, id)
                    }.getOrElse { PhotoReply("failure") }
                    continuation.resume(result)
                }
                continuation.invokeOnCancellation { future.cancel(true) }
            } catch (_: Exception) { continuation.resume(PhotoReply("failure")) }
        }
    }
    @Suppress("DEPRECATION")
    internal fun parse(bundle: Bundle, id: Long): PhotoReply = runCatching {
        if (bundle.hasFileDescriptors()) return PhotoReply("failure")
        val parcel = Parcel.obtain()
        val size = try { parcel.writeBundle(bundle); parcel.dataSize() } finally { parcel.recycle() }
        if (size !in 1..300 * 1024) return PhotoReply("failure")
        val values = bundle.keySet().associateWith { key ->
            if (key == "results") (bundle.get(key) as? ArrayList<*>)?.map { row ->
                (row as? Bundle)?.let { b -> if (b.hasFileDescriptors()) null else b.keySet().associateWith { b.get(it) } }
            } else bundle.get(key)
        }
        val reply = PhotoWire.parse(values, id, size)
        if (reply.rows.any { row ->
                val bitmap = decodePhoto(row.jpeg)
                if (bitmap == null) true else { bitmap.recycle(); false }
            }) PhotoReply("failure") else reply
    }.getOrElse { PhotoReply("failure") }

    fun cancel(id: Long) {
        runCatching { workers.execute {
            runCatching { if (trust() == null) context.contentResolver.call(uri, "cancel", null,
                Bundle().apply { putInt("v", 1); putLong("request_id", id) }) }
        } }
    }
    fun open(handle: String): Boolean = runCatching {
        if (!handle.matches(Regex("[0-9a-f]{32}")) || trust() != null) return false
        context.startActivity(Intent("app.lumen.action.OPEN_PHOTO").setComponent(ComponentName("app.lumen", "app.lumen.MainActivity"))
            .putExtra("handle", handle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
    companion object {
        private val workers = ThreadPoolExecutor(0, 3, 30L, TimeUnit.SECONDS, SynchronousQueue(), { runnable ->
            Thread(runnable, "PhotoIPC").apply { isDaemon = true }
        })
    }
}

/** Header bounds before allocation; reject non-JPEG and malformed decodes. Never disk-cache. */
internal fun decodePhoto(bytes: ByteArray): android.graphics.Bitmap? = runCatching {
    if (bytes.size !in 1..24 * 1024) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outMimeType != "image/jpeg" || options.outWidth !in 1..160 || options.outHeight !in 1..160) return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.takeIf { it.width in 1..160 && it.height in 1..160 }
}.getOrNull()
