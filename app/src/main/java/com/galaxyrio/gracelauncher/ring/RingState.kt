package com.galaxyrio.gracelauncher.ring

import android.app.NotificationManager
import android.content.Intent
import android.view.Display
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class RingMode {
    Breathing, Steady;
    companion object { fun fromStored(value: String?) = entries.firstOrNull { it.name == value } ?: Breathing }
}

/** Icon color: Color keeps the symbol/accent/artwork policy; White is the reference grayscale. Missing/invalid resolves to White. */
enum class RingColorMode {
    Color, White;
    companion object { fun fromStored(value: String?) = entries.firstOrNull { it.name == value } ?: White }
}

/**
 * The black mask needs only the grants and native doze, never a notification: it stays up with an empty icon row.
 * Never while interactive or awake; vendors reporting other states stay unsupported.
 */
fun ringMaskShouldShow(enabled: Boolean, accessibilityGranted: Boolean, notificationAccess: Boolean,
                       interactive: Boolean, displayState: Int): Boolean =
    enabled && accessibilityGranted && notificationAccess && !interactive &&
        (displayState == Display.STATE_DOZE || displayState == Display.STATE_DOZE_SUSPEND)
/** Profile state changes that can silently invalidate a profile's notifications (API 24+ managed-profile and API 31+ profile actions). Used only as a re-read trigger, never as authorization. */
val RING_PROFILE_ACTIONS = listOf(
    Intent.ACTION_PROFILE_AVAILABLE, Intent.ACTION_PROFILE_UNAVAILABLE, Intent.ACTION_PROFILE_ACCESSIBLE, Intent.ACTION_PROFILE_INACCESSIBLE,
    Intent.ACTION_PROFILE_ADDED, Intent.ACTION_PROFILE_REMOVED, Intent.ACTION_MANAGED_PROFILE_AVAILABLE,
    Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE, Intent.ACTION_MANAGED_PROFILE_UNLOCKED, Intent.ACTION_USER_UNLOCKED,
)

/** A render input that calls [onChange] (e.g. invalidate) only when its value actually changes. */
fun <T> repaintOnChange(initial: T, onChange: () -> Unit) = object : ReadWriteProperty<Any?, T> {
    private var value = initial
    override fun getValue(thisRef: Any?, property: KProperty<*>) = value
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        if (this.value != value) { this.value = value; onChange() }
    }
}

const val RING_PERIOD_MS = 2000L
private const val RING_MIN_ALPHA = 0.35f

fun ringAnimates(mode: RingMode, animationsEnabled: Boolean) = mode == RingMode.Breathing && animationsEnabled
/** A frame loop only pulses icons; an empty row (black-only mask), Steady and reduced motion never schedule frames. */
fun ringNeedsFrames(mode: RingMode, animationsEnabled: Boolean, iconCount: Int) = iconCount > 0 && ringAnimates(mode, animationsEnabled)

/** Icons only (the black mask never pulses): a gentle cosine cycle (dim at 0 ms), constant 1 when steady or animations are off. */
fun ringAlpha(mode: RingMode, animationsEnabled: Boolean, elapsedMs: Long): Float {
    if (!ringAnimates(mode, animationsEnabled)) return 1f
    val phase = (elapsedMs % RING_PERIOD_MS).toDouble() / RING_PERIOD_MS
    return (RING_MIN_ALPHA + (1f - RING_MIN_ALPHA) * (0.5 - 0.5 * cos(2 * PI * phase))).toFloat()
}

/** A resource-type small icon of [packageName]; the only symbol kind the ring loads (no URI/file/bitmap icons). */
data class RingIconSource(val packageName: String, val resId: Int)

/** Trusted only when it is a resource of the notifying package itself; anything else falls back to app artwork. */
fun ringTrustedIcon(notifyingPackage: String, iconPackage: String?, resId: Int): RingIconSource? =
    if (iconPackage == notifyingPackage && resId != 0) RingIconSource(notifyingPackage, resId) else null

/** Compact, content-free metadata; [U] is the notification's user identity. [accent] is Notification.color. */
data class RingNotificationMeta<U>(val key: String, val user: U, val packageName: String, val group: String?,
                                   val summary: Boolean, val ongoing: Boolean, val media: Boolean, val secret: Boolean,
                                   val postTime: Long = 0L, val icon: RingIconSource? = null, val accent: Int = 0)

/** One tray symbol per (user, package): its newest eligible notification. */
data class RingItem<U>(val key: String, val user: U, val packageName: String, val icon: RingIconSource?, val accent: Int, val postTime: Long)

/**
 * Per-notification eligibility is unchanged; a summary is hidden only by an eligible child of its user/package/group.
 * Dedup happens after filtering: newest per (user, package), newest first, key breaks ties. Unknown ranking/profile fails closed.
 */
fun <U> ringEligibleItems(metas: Collection<RingNotificationMeta<U>>, rankingAllowed: (String) -> Boolean, profileActive: (U) -> Boolean): List<RingItem<U>> {
    val ok = metas.filter { !it.ongoing && !it.media && !it.secret && rankingAllowed(it.key) && profileActive(it.user) }
    val groupsWithChild = ok.filter { !it.summary && it.group != null }.map { Triple(it.user, it.packageName, it.group) }.toSet()
    return ok.filter { !(it.summary && it.group != null && Triple(it.user, it.packageName, it.group) in groupsWithChild) }
        .sortedWith(compareByDescending<RingNotificationMeta<U>> { it.postTime }.thenBy { it.key })
        .distinctBy { it.user to it.packageName }
        .map { RingItem(it.key, it.user, it.packageName, it.icon, it.accent, it.postTime) }
}

/** Silent notifications qualify; blocked, suspended and DND ambient-suppressed ones do not. */
fun ringRankingAllowed(importance: Int, suspended: Boolean, suppressedVisualEffects: Int) =
    importance != NotificationManager.IMPORTANCE_NONE && !suspended &&
        suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_AMBIENT == 0

/**
 * Separate ring feed from the same listener callbacks as the previews. Keeps only compact metadata
 * (no text/history); unknown state fails closed. Not thread-safe: call on the main thread.
 */
class RingNotificationStore<U> {
    private val metas = linkedMapOf<String, RingNotificationMeta<U>>()
    private var connected = false
    private var ranking: (String) -> Boolean = { false }
    private var profile: (U) -> Boolean = { false }
    private val _items = kotlinx.coroutines.flow.MutableStateFlow<List<RingItem<U>>>(emptyList())
    val items = _items.asStateFlow()

    fun connected(snapshot: List<RingNotificationMeta<U>>, rankingAllowed: (String) -> Boolean, profileActive: (U) -> Boolean) {
        metas.clear(); snapshot.forEach { metas[it.key] = it }
        connected = true; ranking = rankingAllowed; profile = profileActive; publish()
    }
    fun posted(meta: RingNotificationMeta<U>) { if (connected) { metas[meta.key] = meta; publish() } }
    /** Unconditional: a textless notification never had a preview entry. */
    fun removed(key: String) { if (connected && metas.remove(key) != null) publish() }
    fun policy(rankingAllowed: (String) -> Boolean, profileActive: (U) -> Boolean) {
        ranking = rankingAllowed; profile = profileActive; publish()
    }
    /** Re-evaluate with the current policy (profile availability changed). */
    fun refresh() = publish()
    /** Fresh check against the live (re-reading) profile/ranking predicates; unknown state or failure fails closed. */
    fun revalidate(): List<RingItem<U>> {
        if (connected) publish() else _items.value = emptyList()
        return _items.value
    }
    fun disconnected() { connected = false; metas.clear(); ranking = { false }; profile = { false }; _items.value = emptyList() }
    private fun publish() {
        _items.value = if (connected) runCatching { ringEligibleItems(metas.values, ranking, profile) }.getOrDefault(emptyList()) else emptyList()
    }
}
