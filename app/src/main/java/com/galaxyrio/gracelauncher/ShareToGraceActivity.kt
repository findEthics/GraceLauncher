package com.galaxyrio.gracelauncher

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.widget.Toast
import com.galaxyrio.gracelauncher.assistant.ACTION_PROCESS_TEXT
import com.galaxyrio.gracelauncher.assistant.ACTION_SEND
import com.galaxyrio.gracelauncher.assistant.extractSharedText
import java.net.URI
import java.util.LinkedHashMap
import java.util.Locale
import java.util.UUID

/** "Ask Grace" share / text-selection target: validates one transient item, hands it to Home and finishes. */
class ShareToGraceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent.action) {
            ACTION_PROCESS_TEXT -> sendText(sharedText(intent))
            ACTION_SEND -> when (val share = validateSharedAttachment(intent.shareShape())) {
                is SharedAttachmentDecision.Accepted -> {
                    if (assistantEnabled()) forward(ShareDelivery.Attachment(SharedAttachmentUri(share.uri, share.mimeType)))
                    else showDisabled()
                }
                SharedAttachmentDecision.NotAttachment -> sendText(sharedText(intent))
                SharedAttachmentDecision.Rejected -> showRejected()
            }
            Intent.ACTION_SEND_MULTIPLE -> showRejected()
        }
        finish()
    }

    private fun sendText(text: String) {
        if (text.isEmpty()) return
        if (assistantEnabled()) forward(ShareDelivery.Text(text)) else showDisabled()
    }

    private fun sharedText(intent: Intent) = extractSharedText(
        intent.action,
        intent.safeText(Intent.EXTRA_TEXT),
        intent.safeText(Intent.EXTRA_SUBJECT),
        intent.safeText(Intent.EXTRA_PROCESS_TEXT),
    )

    private fun Intent.safeText(name: String): String? = try {
        getCharSequenceExtra(name)?.toString()
    } catch (_: RuntimeException) {
        null
    }

    @Suppress("DEPRECATION") // Raw Bundle access distinguishes a single Uri from malformed/list EXTRA_STREAM values.
    private fun Intent.shareShape(): ShareIntentShape {
        var malformedStream = false
        var streamUris: List<String>? = null
        val streamPresent = try { hasExtra(Intent.EXTRA_STREAM) } catch (_: RuntimeException) { true }
        if (streamPresent) {
            val value = try { extras?.get(Intent.EXTRA_STREAM) } catch (_: RuntimeException) { null }
            if (value is Uri) streamUris = listOf(value.toString())
            else {
                streamUris = emptyList()
                malformedStream = true
            }
        }

        var malformedClip = false
        val clipUris = mutableListOf<String>()
        val clip = try { clipData } catch (_: RuntimeException) { malformedClip = true; null }
        val clipItemCount = try { clip?.itemCount ?: 0 } catch (_: RuntimeException) { malformedClip = true; 0 }
        if (clip != null && clipItemCount != 1) malformedClip = true
        if (clip != null && clipItemCount == 1) try {
            for (index in 0 until clipItemCount) {
                val item = clip.getItemAt(index)
                item.uri?.let { clipUris += it.toString() }
                if (item.intent != null) malformedClip = true
            }
        } catch (_: RuntimeException) {
            malformedClip = true
        }

        var malformedData = false
        val dataUri = try { data?.toString() } catch (_: RuntimeException) { malformedData = true; null }

        val candidates = streamUris.orEmpty() + clipUris
        val readGrant = candidates.isNotEmpty() && flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 &&
            candidates.all { value ->
                runCatching {
                    checkUriPermission(Uri.parse(value), Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                        PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
            }
        return ShareIntentShape(
            action = action,
            mimeType = type,
            streamUris = streamUris,
            malformedStream = malformedStream,
            clipUris = clipUris,
            clipItemCount = clipItemCount,
            malformedClip = malformedClip,
            dataUri = dataUri,
            malformedData = malformedData,
            hasReadGrant = readGrant,
            apiLevel = android.os.Build.VERSION.SDK_INT,
            ownPackageName = packageName,
        )
    }

    /** Only the random token crosses in extras; the attachment URI is data/ClipData solely for Android's scoped grant. */
    private fun forward(delivery: ShareDelivery) {
        val token = ShareDeliveryRelay.enqueue(delivery)
        val target = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_SHARE_DELIVERY)
            .putExtra(MainActivity.EXTRA_SHARE_DELIVERY_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (delivery is ShareDelivery.Attachment) {
            val uri = Uri.parse(delivery.value.uri)
            target.setDataAndType(uri, delivery.value.mimeType)
            target.clipData = ClipData.newRawUri(getString(R.string.ask_grace), uri)
            target.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(target)
        } catch (_: RuntimeException) {
            ShareDeliveryRelay.discard(token)
            showRejected()
        }
    }

    private fun assistantEnabled() = getSharedPreferences("offline_assistant", Context.MODE_PRIVATE)
        .getBoolean("enabled", false)

    private fun showDisabled() = Toast.makeText(this, R.string.ask_grace_disabled, Toast.LENGTH_LONG).show()

    private fun showRejected() = Toast.makeText(this, R.string.ask_grace_attachment_unavailable, Toast.LENGTH_LONG).show()
}

internal const val SHARE_SEND_ACTION = "android.intent.action.SEND"
internal const val DOCX_MIME_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

/** Exact share-sheet filters only; this boundary does not claim that MIME describes the file bytes. */
internal val SHARE_ATTACHMENT_MIME_TYPES = setOf(
    "image/jpeg", "image/jpg", "image/pjpeg", "image/png", "image/webp",
    "application/pdf", "application/x-pdf", DOCX_MIME_TYPE,
    "text/plain", "text/markdown", "text/x-markdown",
)

internal data class ShareIntentShape(
    val action: String?,
    val mimeType: String?,
    /** null means EXTRA_STREAM was absent; an empty/present malformed value is rejected. */
    val streamUris: List<String>? = null,
    val malformedStream: Boolean = false,
    val clipUris: List<String> = emptyList(),
    val clipItemCount: Int = clipUris.size,
    val malformedClip: Boolean = false,
    val dataUri: String? = null,
    val malformedData: Boolean = false,
    val hasReadGrant: Boolean = false,
    val apiLevel: Int = Int.MAX_VALUE,
    val ownPackageName: String = "",
)

internal sealed interface SharedAttachmentDecision {
    data class Accepted(val uri: String, val mimeType: String) : SharedAttachmentDecision
    data object NotAttachment : SharedAttachmentDecision
    data object Rejected : SharedAttachmentDecision
}

internal fun validateSharedAttachment(input: ShareIntentShape): SharedAttachmentDecision {
    if (input.action != SHARE_SEND_ACTION || input.dataUri != null || input.malformedData ||
        input.malformedStream || input.malformedClip) return SharedAttachmentDecision.Rejected
    if (input.streamUris != null && input.streamUris.size != 1) return SharedAttachmentDecision.Rejected
    if (input.clipUris.size > 1 ||
        (input.clipItemCount > 1 && (input.clipUris.isNotEmpty() || input.streamUris != null)) ||
        (input.clipUris.isNotEmpty() && input.clipItemCount != 1)) return SharedAttachmentDecision.Rejected

    val candidates = (input.streamUris.orEmpty() + input.clipUris).distinct()
    if (candidates.size > 1) return SharedAttachmentDecision.Rejected
    val uri = candidates.singleOrNull()
        ?: return if (input.streamUris == null && input.mimeType.normalizedMime() == "text/plain") {
            SharedAttachmentDecision.NotAttachment
        } else SharedAttachmentDecision.Rejected

    val mime = input.mimeType.normalizedMime()
    if (mime !in SHARE_ATTACHMENT_MIME_TYPES || !uri.isSafeShareUri(input.ownPackageName) || !input.hasReadGrant) {
        return SharedAttachmentDecision.Rejected
    }
    if (mime in PDF_MIME_TYPES && input.apiLevel < 35) return SharedAttachmentDecision.Rejected
    return SharedAttachmentDecision.Accepted(uri, mime)
}

private fun String?.normalizedMime(): String = this.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)

private val PDF_MIME_TYPES = setOf("application/pdf", "application/x-pdf")
private val SHARE_AUTHORITY_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,254}")

private fun String.isSafeShareUri(ownPackageName: String): Boolean {
    val parsed = try {
        URI(this)
    } catch (_: Exception) {
        return false
    }
    val authority = parsed.rawAuthority ?: return false
    if (!parsed.scheme.equals("content", ignoreCase = true) || parsed.rawUserInfo != null || parsed.port != -1 ||
        !SHARE_AUTHORITY_PATTERN.matches(authority)) return false
    val normalized = authority.lowercase(Locale.ROOT)
    val own = ownPackageName.lowercase(Locale.ROOT)
    return normalized != own && !normalized.startsWith("$own.")
}

/** The URI/MIME pair is transient and already boundary-validated; bytes are never carried in an Intent bundle. */
internal data class SharedAttachmentUri(val uri: String, val mimeType: String)

internal sealed interface ShareDelivery {
    data class Text(val text: String) : ShareDelivery
    data class Attachment(val value: SharedAttachmentUri) : ShareDelivery
}

/** Process-local, random-token handoff prevents exported MainActivity intents from forging a share delivery. */
internal object ShareDeliveryRelay {
    private const val MAX_PENDING = 8
    private val pending = LinkedHashMap<String, ShareDelivery>()

    @Synchronized
    fun enqueue(delivery: ShareDelivery): String {
        var token: String
        do {
            token = UUID.randomUUID().toString()
        } while (pending.containsKey(token))
        pending[token] = delivery
        while (pending.size > MAX_PENDING) pending.remove(pending.keys.first())
        return token
    }

    @Synchronized
    fun consume(token: String?): ShareDelivery? = token?.let(pending::remove)

    @Synchronized
    fun discard(token: String) {
        pending.remove(token)
    }
}
