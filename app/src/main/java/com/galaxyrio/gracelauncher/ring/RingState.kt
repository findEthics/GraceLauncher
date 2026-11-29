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

/** Native AOD only: never while interactive or awake; vendors reporting other states stay unsupported. */
fun ringShouldRender(enabled: Boolean, hasEligibleNotification: Boolean, accessibilityGranted: Boolean,
                     notificationAccess: Boolean, interactive: Boolean, displayState: Int): Boolean =
    enabled && hasEligibleNotification && accessibilityGranted && notificationAccess && !interactive &&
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

/** Brightness only: a gentle cosine cycle (dim at 0 ms), constant 1 when steady or animations are off. */
fun ringAlpha(mode: RingMode, animationsEnabled: Boolean, elapsedMs: Long): Float {
    if (!ringAnimates(mode, animationsEnabled)) return 1f
    val phase = (elapsedMs % RING_PERIOD_MS).toDouble() / RING_PERIOD_MS
    return (RING_MIN_ALPHA + (1f - RING_MIN_ALPHA) * (0.5 - 0.5 * cos(2 * PI * phase))).toFloat()
}

/** Compact, content-free metadata; [U] is the notification's user identity. */
data class RingNotificationMeta<U>(val key: String, val user: U, val packageName: String, val group: String?,
                                   val summary: Boolean, val ongoing: Boolean, val media: Boolean, val secret: Boolean)

/**
 * A summary is hidden only by an eligible child of its user/package/group; since that child itself
 * qualifies, "any eligible entry" already covers it. Unknown ranking/profile fails closed (false).
 */
fun <U> ringHasEligible(metas: Collection<RingNotificationMeta<U>>, rankingAllowed: (String) -> Boolean, profileActive: (U) -> Boolean) =
    metas.any { !it.ongoing && !it.media && !it.secret && rankingAllowed(it.key) && profileActive(it.user) }

/** Silent notifications qualify; blocked, suspended and DND ambient-suppressed ones do not. */
fun ringRankingAllowed(importance: Int, suspended: Boolean, suppressedVisualEffects: Int) =
    importance != NotificationManager.IMPORTANCE_NONE && !suspended &&
        suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_AMBIENT == 0

/**
 * Separate ring signal fed from the same listener callbacks as the previews. Keeps only compact
 * metadata (no text/history); unknown state fails closed. Not thread-safe: call on the main thread.
 */
class RingNotificationStore<U> {
    private val metas = linkedMapOf<String, RingNotificationMeta<U>>()
    private var connected = false
    private var ranking: (String) -> Boolean = { false }
    private var profile: (U) -> Boolean = { false }
    private val _signal = kotlinx.coroutines.flow.MutableStateFlow(false)
    val signal = _signal.asStateFlow()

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
    fun revalidate(): Boolean {
        if (connected) publish() else _signal.value = false
        return _signal.value
    }

    fun disconnected() { connected = false; metas.clear(); ranking = { false }; profile = { false }; _signal.value = false }

    private fun publish() {
        _signal.value = connected && runCatching { ringHasEligible(metas.values, ranking, profile) }.getOrDefault(false)
    }
}
