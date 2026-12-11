package com.galaxyrio.gracelauncher.data.notifications

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.annotation.MainThread
import androidx.core.app.NotificationCompat
import com.galaxyrio.gracelauncher.data.media.mediaPlayerLaunchOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ephemeral display data. Notification text, icons and intents are never persisted or logged. */
data class AppNotification(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val revision: Long,
    val canDismiss: Boolean,
    val canOpen: Boolean,
    val icon: Icon? = null,
    val canReply: Boolean = false,
    val userSerial: Long? = null,
)

internal fun appNotificationBucketKey(packageName: String, userSerial: Long?): String =
    userSerial?.let { "profile:$it:$packageName" } ?: packageName

enum class NotificationReplyResult {
    Dispatched,
    Unavailable,
    DeviceLocked,
    InvalidText,
    Failed,
}

internal fun replyBlockedByKeyguard(requiresAuthentication: Boolean, isDeviceLocked: Boolean): Boolean =
    requiresAuthentication && isDeviceLocked

@MainThread
internal class AppNotificationStore {
    private data class NotificationGroup(val user: UserHandle, val packageName: String, val key: String)
    private data class ReplyAction(
        val pendingIntent: PendingIntent,
        val remoteInputs: List<RemoteInput>,
        val requiresAuthentication: Boolean,
    )
    private data class Entry(
        val display: AppNotification,
        val profileUser: UserHandle,
        val group: NotificationGroup,
        val summary: Boolean,
        val contentIntent: PendingIntent?,
        val autoCancel: Boolean,
        val replyAction: ReplyAction?,
    )
    private val entries = linkedMapOf<String, Entry>()
    // Include filtered children: cancelling their summary could dismiss notifications we never displayed.
    private val children = mutableMapOf<String, NotificationGroup>()
    private var cancel: ((String) -> Boolean)? = null
    private var resolveWorkProfileSerial: (UserHandle) -> Long? = { null }
    private var visible: (String) -> Boolean = { true }
    private var revision = 0L
    private val _state = MutableStateFlow<Map<String, List<AppNotification>>>(emptyMap())
    val state = _state.asStateFlow()

    fun connected(
        notifications: List<StatusBarNotification>,
        resolveWorkProfileSerial: (UserHandle) -> Long? = { null },
        cancelNotification: (String) -> Boolean,
    ) {
        cancel = cancelNotification
        this.resolveWorkProfileSerial = resolveWorkProfileSerial
        visible = { true }
        replaceActiveNotifications(notifications)
    }

    fun resnapshotWork(notifications: List<StatusBarNotification>?) {
        if (cancel == null) return
        if (notifications == null) {
            entries.entries.removeAll { it.value.display.userSerial != null }
            publish()
            return
        }
        replaceActiveNotifications(notifications, workOnly = true)
    }

    fun posted(sbn: StatusBarNotification) {
        if (cancel == null) return
        trackChild(sbn)
        val entry = parse(sbn)
        if (entry == null) entries.remove(sbn.key) else entries[sbn.key] = entry
        publish()
    }

    fun removed(key: String) {
        children.remove(key)
        if (entries.remove(key) != null) publish()
    }

    fun ranking(isVisible: (String) -> Boolean) { visible = isVisible; publish() }

    fun refreshProfileVisibility() = publish()

    fun disconnected() {
        cancel = null; resolveWorkProfileSerial = { null }; visible = { true }; entries.clear(); children.clear(); _state.value = emptyMap()
    }

    fun dismiss(key: String, revision: Long): Boolean {
        val entry = entries[key]?.takeIf {
            it.display.revision == revision && it.display.canDismiss && visible(key) && hasActiveProfile(it)
        } ?: return false
        // Wait for onNotificationRemoved; the system owns dismissal, including deleteIntent.
        // In particular, do not cancel an app-wide group when swiping just one child.
        return cancel?.invoke(entry.display.key) == true
    }

    fun dismissAll(notifications: List<AppNotification>) {
        val first = notifications.firstOrNull() ?: return
        if (notifications.any { it.packageName != first.packageName || it.userSerial != first.userSerial }) return
        val selected = notifications.mapNotNull { notification ->
            entries[notification.key]?.takeIf {
                it.display == notification && it.display.canDismiss && visible(notification.key) && hasActiveProfile(it)
            }
        }
        val groups = selected.map { it.group }.toSet()
        val summaries = entries.values.filter { it.summary && it.group in groups }
        val accepted = selected.filterNot { it.summary }.filter {
            dismiss(it.display.key, it.display.revision)
        }.associate { it.display.key to it.display.revision }
        summaries.forEach { summary ->
            val allChildrenDismissed = children.filterValues { it == summary.group }.keys.all { key ->
                accepted[key] != null && entries[key]?.display?.revision == accepted[key]
            }
            if (allChildrenDismissed) dismiss(summary.display.key, summary.display.revision)
        }
    }

    private fun trackChild(sbn: StatusBarNotification, target: MutableMap<String, NotificationGroup> = children) {
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) target.remove(sbn.key)
        else target[sbn.key] = NotificationGroup(sbn.user, sbn.packageName, sbn.groupKey)
    }

    private fun replaceActiveNotifications(notifications: List<StatusBarNotification>, workOnly: Boolean = false) {
        val personalUser = Process.myUserHandle()
        val nextEntries = linkedMapOf<String, Entry>()
        val nextChildren = mutableMapOf<String, NotificationGroup>()
        notifications.forEach { sbn ->
            if (workOnly && sbn.user == personalUser) return@forEach
            trackChild(sbn, nextChildren)
            parse(sbn)?.let { nextEntries[sbn.key] = it }
        }
        entries.entries.removeAll { !workOnly || it.value.profileUser != personalUser }
        children.entries.removeAll { !workOnly || it.value.user != personalUser }
        entries.putAll(nextEntries)
        children.putAll(nextChildren)
        publish()
    }

    fun open(context: Context, key: String, revision: Long): Boolean {
        val entry = entries[key]?.takeIf { it.display.revision == revision && visible(key) && hasActiveProfile(it) } ?: return false
        val intent = entry.contentIntent ?: return false
        return runCatching {
            intent.send(context, 0, null, null, null, null, mediaPlayerLaunchOptions().toBundle())
            if (entry.autoCancel && entry.display.canDismiss) dismiss(key, revision)
        }.isSuccess
    }

    fun reply(context: Context, key: String, revision: Long, text: String): NotificationReplyResult {
        if (text.isBlank()) return NotificationReplyResult.InvalidText
        if (cancel == null) return NotificationReplyResult.Unavailable
        val entry = entries[key]?.takeIf {
            it.display.revision == revision && it.display.canReply && visible(key) && hasActiveProfile(it)
        } ?: return NotificationReplyResult.Unavailable
        val action = entry.replyAction ?: return NotificationReplyResult.Unavailable
        if (replyBlockedByKeyguard(action.requiresAuthentication,
                context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true))
            return NotificationReplyResult.DeviceLocked

        return try {
            val results = Bundle().apply { action.remoteInputs.forEach { putCharSequence(it.resultKey, text) } }
            val intent = Intent()
            RemoteInput.addResultsToIntent(action.remoteInputs.toTypedArray(), intent, results)
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            action.pendingIntent.send(context, 0, intent)
            NotificationReplyResult.Dispatched
        } catch (_: PendingIntent.CanceledException) {
            NotificationReplyResult.Failed
        } catch (_: RuntimeException) {
            NotificationReplyResult.Failed
        }
    }

    private fun publish() {
        val eligible = entries.values.filter { visible(it.display.key) && hasActiveProfile(it) }
        val groupsWithChildren = eligible.filterNot { it.summary }
            .map { it.group }.toSet()
        _state.value = eligible.filterNot {
            it.summary && it.group in groupsWithChildren
        }.map { it.display }.sortedByDescending { it.postedAt }
            .groupBy { appNotificationBucketKey(it.packageName, it.userSerial) }
    }

    private fun hasActiveProfile(entry: Entry): Boolean {
        if (entry.profileUser == Process.myUserHandle()) return entry.display.userSerial == null
        val serial = entry.display.userSerial ?: return false
        return runCatching { resolveWorkProfileSerial(entry.profileUser) == serial }.getOrDefault(false)
    }

    private fun parse(sbn: StatusBarNotification): Entry? = runCatching {
        val userSerial = if (sbn.user == Process.myUserHandle()) null
            else resolveWorkProfileSerial(sbn.user) ?: return null
        val notification = sbn.notification
        val extras = notification.extras ?: return null
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION) || notification.visibility == Notification.VISIBILITY_SECRET) return null
        val messaging = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val messages = messaging?.messages.orEmpty().takeLast(8)
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = when {
            messages.isNotEmpty() -> messages.joinToString("\n") { message ->
                val sender = message.person?.name?.toString()?.trim().orEmpty()
                val text = message.text?.toString().orEmpty()
                if (sender.isEmpty()) text else "$sender: $text"
            }
            !extras.getCharSequence(Notification.EXTRA_BIG_TEXT).isNullOrBlank() -> extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
            !extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).isNullOrEmpty() -> extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)!!.joinToString("\n")
            else -> extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        }.trim()
        if (title.isBlank() && body.isBlank()) return null
        // ponytail: first free-form action only; add a chooser if apps expose multiple reply targets.
        val replyAction = notification.actions.orEmpty().firstNotNullOfOrNull { action ->
            runCatching {
                val pendingIntent = action.actionIntent ?: return@runCatching null
                val inputs = action.remoteInputs.orEmpty().filter {
                    it.allowFreeFormInput && !it.isDataOnly && it.resultKey.isNotBlank()
                }
                if (inputs.isEmpty() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && pendingIntent.isImmutable))
                    return@runCatching null
                val requiresAuthentication = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && action.isAuthenticationRequired
                // Public keyguard checks cover the launcher user, not a separate work challenge.
                // Leave authentication-required work replies to Android's notification UI.
                if (userSerial != null && requiresAuthentication) return@runCatching null
                ReplyAction(pendingIntent, inputs, requiresAuthentication)
            }.getOrNull()
        }
        Entry(
            display = AppNotification(sbn.key, sbn.packageName, title.take(256), body.take(8192),
                sbn.postTime, ++revision, sbn.isClearable, notification.contentIntent != null,
                notification.getLargeIcon(), canReply = replyAction != null, userSerial = userSerial),
            profileUser = sbn.user,
            group = NotificationGroup(sbn.user, sbn.packageName, sbn.groupKey),
            summary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            contentIntent = notification.contentIntent,
            autoCancel = notification.flags and Notification.FLAG_AUTO_CANCEL != 0,
            replyAction = replyAction,
        )
    }.getOrNull()
}

internal val appNotifications = AppNotificationStore()
