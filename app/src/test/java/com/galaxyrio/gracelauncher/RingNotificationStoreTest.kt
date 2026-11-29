package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.ring.*
import org.junit.Assert.*
import org.junit.Test

class RingNotificationStoreTest {
    private fun meta(key: String, ongoing: Boolean = false, user: String = "me") =
        RingNotificationMeta(key, user, "pkg", "g", false, ongoing, false, false)
    private val allow: (String) -> Boolean = { true }
    private val active: (String) -> Boolean = { it == "me" }

    @Test fun textlessNotificationRaisesAndItsRemovalClearsTheSignal() {
        val store = RingNotificationStore<String>()
        assertFalse(store.signal.value)
        store.connected(emptyList(), allow, active)
        store.posted(meta("1")); assertTrue(store.signal.value)
        store.removed("1"); assertFalse(store.signal.value)
    }

    @Test fun postsBeforeConnectionAreIgnoredAndDisconnectClears() {
        val store = RingNotificationStore<String>()
        store.posted(meta("1")); assertFalse(store.signal.value)
        store.connected(listOf(meta("1")), allow, active); assertTrue(store.signal.value)
        store.disconnected(); assertFalse(store.signal.value)
        store.posted(meta("2")); assertFalse(store.signal.value)
    }

    @Test fun updateToOngoingDropsTheSignal() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1")), allow, active)
        store.posted(meta("1", ongoing = true)); assertFalse(store.signal.value)
    }

    @Test fun rankingAndProfileChangesRecompute() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1"), meta("w", user = "work")), { it != "1" }, active)
        assertFalse(store.signal.value) // "1" suppressed, work profile inactive
        store.policy(allow, { true }); assertTrue(store.signal.value)
        store.policy(allow, active); assertTrue(store.signal.value)
        store.policy({ false }, active); assertFalse(store.signal.value)
    }

    @Test fun reconnectRebuildsFromTheSnapshot() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1")), allow, active); store.removed("1")
        store.connected(listOf(meta("2")), allow, active); assertTrue(store.signal.value)
    }

    @Test fun revalidateDropsASignalWhoseProfileStoppedBeingAccessible() {
        var workOk = true
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("w", user = "work")), allow, { it == "me" || workOk })
        assertTrue(store.signal.value)
        workOk = false // quiet/lock with no callback yet: cached signal is stale
        assertTrue(store.signal.value)
        assertFalse(store.revalidate()); assertFalse(store.signal.value)
        workOk = true; assertTrue(store.revalidate()); assertTrue(store.signal.value)
    }

    @Test fun revalidateFailsClosedOnUnknownStateAndWhenDisconnected() {
        val store = RingNotificationStore<String>()
        assertFalse(store.revalidate())
        store.connected(listOf(meta("1")), allow, { error("unknown profile") })
        assertFalse(store.revalidate()); assertFalse(store.signal.value)
        store.connected(listOf(meta("1")), allow, active); store.disconnected()
        assertFalse(store.revalidate())
    }

    @Test fun profileBroadcastsCoverSupportedSdksWithoutTrustingExtras() {
        val actions = RING_PROFILE_ACTIONS
        listOf(android.content.Intent.ACTION_PROFILE_AVAILABLE, android.content.Intent.ACTION_PROFILE_UNAVAILABLE,
            android.content.Intent.ACTION_PROFILE_ACCESSIBLE, android.content.Intent.ACTION_PROFILE_INACCESSIBLE,
            android.content.Intent.ACTION_PROFILE_ADDED, android.content.Intent.ACTION_PROFILE_REMOVED,
            android.content.Intent.ACTION_MANAGED_PROFILE_AVAILABLE, android.content.Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
            android.content.Intent.ACTION_MANAGED_PROFILE_UNLOCKED, android.content.Intent.ACTION_USER_UNLOCKED)
            .forEach { assertTrue(it, it in actions) }
    }
}
