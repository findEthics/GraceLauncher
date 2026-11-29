package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.ring.*
import org.junit.Assert.*
import org.junit.Test

private val RingNotificationStore<String>.has get() = items.value.isNotEmpty()

class RingNotificationStoreTest {
    private fun meta(key: String, ongoing: Boolean = false, user: String = "me", pkg: String = "pkg", post: Long = 0, icon: Int = 1, accent: Int = 0) =
        RingNotificationMeta(key, user, pkg, "g", false, ongoing, false, false, post, RingIconSource(pkg, icon), accent)
    private val RingNotificationStore<String>.packages get() = items.value.map { it.packageName }
    private val allow: (String) -> Boolean = { true }
    private val active: (String) -> Boolean = { it == "me" }

    @Test fun textlessNotificationRaisesAndItsRemovalClearsTheSignal() {
        val store = RingNotificationStore<String>()
        assertFalse(store.has)
        store.connected(emptyList(), allow, active)
        store.posted(meta("1")); assertTrue(store.has)
        store.removed("1"); assertFalse(store.has)
    }

    @Test fun postsBeforeConnectionAreIgnoredAndDisconnectClears() {
        val store = RingNotificationStore<String>()
        store.posted(meta("1")); assertFalse(store.has)
        store.connected(listOf(meta("1")), allow, active); assertTrue(store.has)
        store.disconnected(); assertFalse(store.has)
        store.posted(meta("2")); assertFalse(store.has)
    }

    @Test fun updateToOngoingDropsTheSignal() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1")), allow, active)
        store.posted(meta("1", ongoing = true)); assertFalse(store.has)
    }

    @Test fun rankingAndProfileChangesRecompute() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1"), meta("w", user = "work")), { it != "1" }, active)
        assertFalse(store.has) // "1" suppressed, work profile inactive
        store.policy(allow, { true }); assertTrue(store.has)
        store.policy(allow, active); assertTrue(store.has)
        store.policy({ false }, active); assertFalse(store.has)
    }

    @Test fun reconnectRebuildsFromTheSnapshot() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1")), allow, active); store.removed("1")
        store.connected(listOf(meta("2")), allow, active); assertTrue(store.has)
    }

    @Test fun revalidateDropsASignalWhoseProfileStoppedBeingAccessible() {
        var workOk = true
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("w", user = "work")), allow, { it == "me" || workOk })
        assertTrue(store.has)
        workOk = false // quiet/lock with no callback yet: cached signal is stale
        assertTrue(store.has)
        assertFalse(store.revalidate().isNotEmpty()); assertFalse(store.has)
        workOk = true; assertTrue(store.revalidate().isNotEmpty()); assertTrue(store.has)
    }

    @Test fun revalidateFailsClosedOnUnknownStateAndWhenDisconnected() {
        val store = RingNotificationStore<String>()
        assertFalse(store.revalidate().isNotEmpty())
        store.connected(listOf(meta("1")), allow, { error("unknown profile") })
        assertFalse(store.revalidate().isNotEmpty()); assertFalse(store.has)
        store.connected(listOf(meta("1")), allow, active); store.disconnected()
        assertFalse(store.revalidate().isNotEmpty())
    }

    @Test fun membershipTransitionsAThenABThenBThenEmpty() {
        val store = RingNotificationStore<String>()
        store.connected(emptyList(), allow, active)
        store.posted(meta("a", pkg = "A", post = 1)); assertEquals(listOf("A"), store.packages)
        store.posted(meta("b", pkg = "B", post = 2)); assertEquals(listOf("B", "A"), store.packages)
        store.removed("a"); assertEquals(listOf("B"), store.packages)
        store.removed("b"); assertTrue(store.items.value.isEmpty())
    }

    @Test fun removingTheNewestRevealsTheNextForTheSameApp() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("old", post = 1, icon = 1), meta("new", post = 2, icon = 2)), allow, active)
        assertEquals(2, store.items.value.single().icon!!.resId)
        store.removed("new"); assertEquals(1, store.items.value.single().icon!!.resId)
    }

    @Test fun sameAppSymbolAndAccentReplacementPublishes() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1", icon = 1, accent = 0xFF112233.toInt())), allow, active)
        val before = store.items.value
        store.posted(meta("1", icon = 2, accent = 0xFF445566.toInt()))
        assertNotEquals(before, store.items.value)
        assertEquals(2, store.items.value.single().icon!!.resId); assertEquals(0xFF445566.toInt(), store.items.value.single().accent)
    }

    @Test fun personalAndWorkOfOneAppStaySeparateAndProfileLossDropsOnlyWork() {
        var workOk = true
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("p", post = 1), meta("w", user = "work", post = 2)), allow, { it == "me" || workOk })
        assertEquals(listOf("w", "p"), store.items.value.map { it.key })
        workOk = false; assertEquals(listOf("p"), store.revalidate().map { it.key })
    }

    @Test fun disconnectClearsItemsAndReconnectRebuilds() {
        val store = RingNotificationStore<String>()
        store.connected(listOf(meta("1")), allow, active); store.disconnected()
        assertTrue(store.items.value.isEmpty())
        store.connected(listOf(meta("2")), allow, active); assertEquals(listOf("2"), store.items.value.map { it.key })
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
