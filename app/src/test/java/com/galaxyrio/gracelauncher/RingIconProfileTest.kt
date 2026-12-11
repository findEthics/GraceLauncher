package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.ring.RingIconSource
import com.galaxyrio.gracelauncher.ring.RingItem
import com.galaxyrio.gracelauncher.ring.ringProfileAsset
import com.galaxyrio.gracelauncher.ring.ringWhiteAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RingIconProfileTest {
    private fun item(user: String) = RingItem(
        key = "$user:shared",
        user = user,
        packageName = "com.example.shared",
        icon = RingIconSource("com.example.shared", 1),
        accent = 0,
        postTime = 1L,
    )

    @Test fun samePackageUsesTheAssetForEachNotificationUser() {
        val ownerLoads = mutableListOf<String>()
        val profileLoads = mutableListOf<Pair<String, String>>()
        val items = listOf(item("personal"), item("work"))

        val assets = items.map { notification ->
            ringProfileAsset(
                notification,
                "personal",
                ownerAsset = { ownerLoads += it.packageName; "owner:${it.packageName}" },
                profileAsset = { profileLoads += it.packageName to it.user; "profile:${it.packageName}:${it.user}" },
            )
        }

        assertEquals(listOf("owner:com.example.shared", "profile:com.example.shared:work"), assets)
        assertEquals(listOf("com.example.shared"), ownerLoads)
        assertEquals(listOf("com.example.shared" to "work"), profileLoads)
    }

    @Test fun missingOrDeniedProfileAssetDoesNotFallBackToTheSamePackageOwnerAsset() {
        val work = item("work")
        var ownerLoads = 0

        fun resolve(profileAsset: (RingItem<String>) -> String?) = ringProfileAsset(
            work,
            "personal",
            ownerAsset = { ownerLoads++; "personal:${it.packageName}" },
            profileAsset = profileAsset,
        )

        assertNull(resolve { null })
        assertNull(resolve { throw SecurityException("profile unavailable") })
        assertEquals(0, ownerLoads)
    }

    @Test fun whiteModePrefersBadgedWorkArtworkAndKeepsSmallGlyphAsFallback() {
        val work = item("work")
        var smallLoads = 0
        var badgedLoads = 0

        val selected = ringWhiteAsset(
            work,
            "personal",
            smallIcon = { smallLoads++; "small:${it.packageName}:${it.user}" },
            badgedArtwork = { badgedLoads++; "badged:${it.packageName}:${it.user}" },
        )
        assertEquals("badged:com.example.shared:work", selected)
        assertEquals(0, smallLoads)
        assertEquals(1, badgedLoads)

        val fallback = ringWhiteAsset(
            work,
            "personal",
            smallIcon = { "small:${it.packageName}:${it.user}" },
            badgedArtwork = { null },
        )
        assertEquals("small:com.example.shared:work", fallback)

        val denied = ringWhiteAsset(
            work,
            "personal",
            smallIcon = { "small:${it.packageName}:${it.user}" },
            badgedArtwork = { throw SecurityException("profile artwork unavailable") },
        )
        assertEquals("small:com.example.shared:work", denied)
    }

    @Test fun whiteModeKeepsPersonalSmallGlyphPriority() {
        var badgedLoads = 0
        val selected = ringWhiteAsset(
            item("personal"),
            "personal",
            smallIcon = { "small:${it.packageName}:${it.user}" },
            badgedArtwork = { badgedLoads++; "artwork:${it.packageName}:${it.user}" },
        )

        assertEquals("small:com.example.shared:personal", selected)
        assertEquals(0, badgedLoads)
    }
}
