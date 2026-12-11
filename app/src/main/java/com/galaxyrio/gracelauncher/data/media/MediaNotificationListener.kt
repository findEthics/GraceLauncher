package com.galaxyrio.gracelauncher.data.media

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.graphics.drawable.Icon
import android.media.session.MediaSession
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.annotation.MainThread
import com.galaxyrio.gracelauncher.data.isWorkProfile
import com.galaxyrio.gracelauncher.data.notifications.appNotifications
import com.galaxyrio.gracelauncher.ring.RingNotificationMeta
import com.galaxyrio.gracelauncher.ring.RING_PROFILE_ACTIONS
import com.galaxyrio.gracelauncher.ring.RingNotificationStore
import com.galaxyrio.gracelauncher.ring.ringRankingAllowed
import com.galaxyrio.gracelauncher.ring.ringTrustedIcon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Keep only media-notification identity, not notification text, artwork or actions. */
internal data class MediaNotificationRef(val key: String, val packageName: String, val token: MediaSession.Token)

internal data class MediaNotificationSnapshot(
    val connected: Boolean = false,
    val notifications: List<MediaNotificationRef> = emptyList(),
) {
    fun contains(packageName: String, token: MediaSession.Token): Boolean = connected &&
        notifications.any { it.packageName == packageName && it.token == token }
}

@MainThread
internal class MediaNotificationStore {
    private val references = linkedMapOf<String, MediaNotificationRef>()
    private val _state = MutableStateFlow(MediaNotificationSnapshot())
    val state = _state.asStateFlow()

    fun connected(notifications: List<StatusBarNotification>) {
        references.clear()
        notifications.mapNotNull(::mediaNotificationRef).forEach { references[it.key] = it }
        publish()
    }

    fun posted(notification: StatusBarNotification) {
        if (!_state.value.connected) return
        val media = mediaNotificationRef(notification)
        // A notification can be updated in-place from MediaStyle to an ordinary notification.
        val changed = if (media == null) references.remove(notification.key) != null
            else references.put(media.key, media) != media
        if (changed) publish()
    }

    fun removed(key: String) {
        // Removal callbacks may carry a light notification with no media extras.
        if (references.remove(key) != null) publish()
    }

    fun disconnected() {
        references.clear()
        _state.value = MediaNotificationSnapshot()
    }

    private fun publish() {
        _state.value = MediaNotificationSnapshot(connected = true, notifications = references.values.toList())
    }
}

internal val mediaNotifications = MediaNotificationStore()

/** Separate from the previews: includes textless/silent notifications, carries no notification content. */
internal val ringNotifications = RingNotificationStore<UserHandle>()

private fun ringMeta(sbn: StatusBarNotification): RingNotificationMeta<UserHandle> {
    val n = sbn.notification
    return RingNotificationMeta(
        sbn.key, sbn.user, sbn.packageName, sbn.groupKey,
        summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
        ongoing = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0,
        media = n.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) != false, // unreadable extras fail closed
        secret = n.visibility == Notification.VISIBILITY_SECRET,
        postTime = sbn.postTime,
        icon = runCatching { n.smallIcon?.takeIf { it.type == Icon.TYPE_RESOURCE }?.let { ringTrustedIcon(sbn.packageName, it.resPackage, it.resId) } }.getOrNull(),
        accent = n.color,
    )
}

/** One system binding feeds app messages and media-notification visibility independently. */
class MediaNotificationListener : NotificationListenerService() {
    private var profileReceiver: BroadcastReceiver? = null

    override fun onListenerConnected() {
        registerProfileReceiver()
        // Bootstrap only after binding, so existing paused notifications survive a launcher restart.
        try {
            val notifications = activeNotifications.orEmpty().toList()
            mediaNotifications.connected(notifications)
            appNotifications.connected(
                notifications = notifications,
                resolveWorkProfileSerial = ::resolveWorkProfileSerial,
                cancelNotification = { key -> runCatching { cancelNotification(key) }.isSuccess },
            )
            updateAppRanking(currentRanking)
            resnapshotRing(notifications)
        } catch (_: RuntimeException) {
            mediaNotifications.disconnected()
            appNotifications.disconnected()
            ringNotifications.disconnected()
        }
    }

    private fun resnapshotRing(notifications: List<StatusBarNotification>) {
        ringNotifications.connected(runCatching { notifications.map(::ringMeta) }.getOrDefault(emptyList()), ringRanking(currentRanking), ::ringProfileActive)
    }

    /** Unknown ranking fails closed for the ring only; the preview keeps its own fallback. */
    private fun ringRanking(rankingMap: RankingMap?): (String) -> Boolean = { key ->
        runCatching {
            val ranking = Ranking()
            rankingMap != null && rankingMap.getRanking(key, ranking) &&
                ringRankingAllowed(ranking.importance, ranking.isSuspended, ranking.suppressedVisualEffects)
        }.getOrDefault(false)
    }

    private fun ringProfileActive(user: UserHandle) = user == Process.myUserHandle() || resolveWorkProfileSerial(user) != null

    /** Profile lock/quiet/removal can change with no notification callback; re-read, never trust broadcast extras. */
    private fun registerProfileReceiver() {
        if (profileReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val snapshot = runCatching { activeNotifications?.toList() }
                runCatching { appNotifications.resnapshotWork(snapshot.getOrNull()) }
                    .onFailure { runCatching { appNotifications.resnapshotWork(null) } }
                runCatching { resnapshotRing(snapshot.getOrThrow().orEmpty()) }
                    .onFailure { ringNotifications.disconnected() }
            }
        }
        val filter = IntentFilter().apply { RING_PROFILE_ACTIONS.forEach(::addAction) }
        profileReceiver = receiver
        androidx.core.content.ContextCompat.registerReceiver(this, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun unregisterProfileReceiver() {
        profileReceiver?.let { runCatching { unregisterReceiver(it) } }
        profileReceiver = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        updateAppRanking(currentRanking)
        mediaNotifications.posted(sbn)
        appNotifications.posted(sbn)
        runCatching { ringNotifications.policy(ringRanking(currentRanking), ::ringProfileActive); ringNotifications.posted(ringMeta(sbn)) }
            .onFailure { ringNotifications.disconnected() }
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        mediaNotifications.removed(sbn.key)
        appNotifications.removed(sbn.key)
        ringNotifications.removed(sbn.key)
    }
    override fun onNotificationRankingUpdate(rankingMap: RankingMap) {
        updateAppRanking(rankingMap)
        ringNotifications.policy(ringRanking(rankingMap), ::ringProfileActive)
    }
    private fun updateAppRanking(rankingMap: RankingMap?) {
        appNotifications.ranking { key ->
            val ranking = Ranking()
            rankingMap == null || !rankingMap.getRanking(key, ranking) ||
                (!ranking.isSuspended && ranking.importance != NotificationManager.IMPORTANCE_NONE)
        }
    }
    override fun onListenerDisconnected() {
        unregisterProfileReceiver(); mediaNotifications.disconnected(); appNotifications.disconnected(); ringNotifications.disconnected()
    }

    private fun resolveWorkProfileSerial(user: UserHandle): Long? {
        if (user == Process.myUserHandle()) return null
        return runCatching {
            val launcherApps = getSystemService(LauncherApps::class.java) ?: return null
            if (user !in launcherApps.profiles) return null
            val managed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                runCatching { launcherApps.getLauncherUserInfo(user)?.userType == UserManager.USER_TYPE_PROFILE_MANAGED }
                    .getOrDefault(false)
            if (!isWorkProfile(Build.VERSION.SDK_INT, isCurrentUser = false, isManagedProfile = managed)) return null
            val userManager = getSystemService(UserManager::class.java) ?: return null
            if (userManager.isQuietModeEnabled(user) || !userManager.isUserUnlocked(user)) return null
            userManager.getSerialNumberForUser(user).takeIf { it >= 0 }
        }.getOrNull()
    }

    override fun onDestroy() {
        unregisterProfileReceiver()
        mediaNotifications.disconnected()
        appNotifications.disconnected()
        ringNotifications.disconnected()
        super.onDestroy()
    }
}

@Suppress("DEPRECATION")
private fun mediaNotificationRef(sbn: StatusBarNotification): MediaNotificationRef? = runCatching {
    val extras = sbn.notification.extras ?: return null
    val token = if (Build.VERSION.SDK_INT >= 33) {
        extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
    } else {
        extras.getParcelable(Notification.EXTRA_MEDIA_SESSION) as? MediaSession.Token
    } ?: return null
    MediaNotificationRef(sbn.key, sbn.packageName, token)
}.getOrNull()
