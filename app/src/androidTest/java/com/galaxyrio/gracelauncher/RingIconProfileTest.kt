package com.galaxyrio.gracelauncher

import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.ring.RingColorMode
import com.galaxyrio.gracelauncher.ring.RingIconCache
import com.galaxyrio.gracelauncher.ring.RingIconSource
import com.galaxyrio.gracelauncher.ring.RingItem
import com.galaxyrio.gracelauncher.ring.ringColorPixels
import com.galaxyrio.gracelauncher.ring.ringDominantColor
import com.galaxyrio.gracelauncher.ring.ringSymbolTint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RingIconProfileTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val launcherApps = requireNotNull(context.getSystemService(LauncherApps::class.java))
    private val owner = Process.myUserHandle()

    @Test fun samePackageNotificationGlyphUsesTheWorkUsersApplicationResources() {
        val work = managedProfile()
        val ownerPackages = launcherApps.getActivityList(null, owner).map { it.applicationInfo.packageName }.toSet()
        val workActivities = launcherApps.getActivityList(null, work).groupBy { it.applicationInfo.packageName }
        var selected: Triple<String, ApplicationInfo, IntArray>? = null

        for (packageName in ownerPackages.intersect(workActivities.keys)) {
            val ownerInfo = ownerApplicationInfo(packageName) ?: continue
            val workInfo = profileApplicationInfo(packageName, work) ?: continue
            if (ownerInfo.icon == 0 || workInfo.icon == 0) continue
            val ownerPixels = ownerGlyph(packageName, ownerInfo) ?: continue
            val workPixels = profileGlyph(packageName, workInfo) ?: continue
            if (sameAlphaMask(ownerPixels, workPixels)) continue

            val stock = workActivities[packageName]?.firstOrNull()?.getIcon(0) ?: continue
            val tint = ringSymbolTint(ringDominantColor(pixels(stock)), 0)?.color ?: THEME_TINT
            selected = Triple(packageName, workInfo, ringColorPixels(workPixels, ICON_SIZE, tint))
            break
        }

        assumeTrue("Need a managed profile with a shared package whose resource masks differ", selected != null)
        val (packageName, workInfo, expected) = requireNotNull(selected)
        val item = item(work, packageName, RingIconSource(packageName, workInfo.icon))
        val actual = render(item, RingColorMode.Color)
        assertNotNull("Work-profile glyph should resolve", actual)
        assertArrayEquals(expected, bitmapPixels(requireNotNull(actual)))
    }

    @Test fun workOnlyPackageWithoutLauncherActivityUsesItsProfileApplicationInfo() {
        val work = managedProfile()
        val packageName = WORK_PROFILE_FIXTURE_PACKAGE
        val appInfo = profileApplicationInfo(packageName, work)
            ?: throw AssertionError("Install $packageName in the managed profile before running this test")
        assertNull("$packageName must be installed only in the managed profile", ownerApplicationInfo(packageName))
        assertTrue("$packageName must provide an application icon", appInfo.icon != 0)
        assertTrue("$packageName must not declare a launcher activity", launcherApps.getActivityList(packageName, work).isEmpty())
        val stock = appInfo.loadUnbadgedIcon(context.packageManager)
        val expectedGlyph = ringColorPixels(
            profileGlyph(packageName, appInfo),
            ICON_SIZE,
            ringSymbolTint(ringDominantColor(pixels(stock)), 0)?.color ?: THEME_TINT,
        )
        val actualGlyph = render(item(work, packageName, RingIconSource(packageName, appInfo.icon)), RingColorMode.Color)
        assertNotNull("Work-profile resource glyph should resolve without an owner copy", actualGlyph)
        assertArrayEquals(expectedGlyph, bitmapPixels(requireNotNull(actualGlyph)))

        val expectedArtwork = context.packageManager.getUserBadgedIcon(stock, work)
        val actualArtwork = render(item(work, packageName, icon = null), RingColorMode.White)

        assertNotNull("Work-only stock artwork should load without a launcher activity", actualArtwork)
        assertArrayEquals(whitePixels(expectedArtwork), bitmapPixels(requireNotNull(actualArtwork)))
    }

    @Test fun unavailableWorkResourceNeverFallsBackToThePersonalCopy() {
        val work = managedProfile()
        val packageName = context.packageName
        val ownerInfo = ownerApplicationInfo(packageName)
            ?: throw AssertionError("The instrumentation target $packageName must be installed for the owner")
        assertTrue("The instrumentation target must provide an application icon", ownerInfo.icon != 0)
        assertNull("The instrumentation target must be unavailable in the managed profile", profileApplicationInfo(packageName, work))
        val item = item(work, packageName, RingIconSource(packageName, ownerInfo.icon))

        assertNull("Missing/denied profile resources must not expose the personal icon", render(item, RingColorMode.White))
    }

    private fun managedProfile(): UserHandle {
        val profile = launcherApps.profiles.firstOrNull { user ->
            user != owner && (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM ||
                runCatching { launcherApps.getLauncherUserInfo(user)?.userType == UserManager.USER_TYPE_PROFILE_MANAGED }.getOrDefault(false))
        }
        assumeTrue("A running managed profile is required", profile != null)
        return requireNotNull(profile)
    }

    private fun item(user: UserHandle, packageName: String, icon: RingIconSource?) =
        RingItem("${user.hashCode()}:$packageName", user, packageName, icon, 0, 1L)

    private fun ownerApplicationInfo(packageName: String): ApplicationInfo? =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()

    private fun profileApplicationInfo(packageName: String, user: UserHandle): ApplicationInfo? =
        runCatching { launcherApps.getApplicationInfo(packageName, 0, user) }.getOrNull()

    private fun ownerGlyph(packageName: String, info: ApplicationInfo): IntArray? {
        val drawable = runCatching { context.createPackageContext(packageName, 0).getDrawable(info.icon) }.getOrNull() ?: return null
        return pixels(drawable)
    }

    private fun profileGlyph(packageName: String, info: ApplicationInfo): IntArray? {
        val drawable = runCatching { context.packageManager.getDrawable(packageName, info.icon, info) }.getOrNull() ?: return null
        return pixels(drawable)
    }

    private fun render(item: RingItem<UserHandle>, mode: RingColorMode): Bitmap? =
        RingIconCache(context).prepare(listOf(item), ICON_SIZE, mode).render { THEME_TINT }.singleOrNull()

    private fun pixels(drawable: Drawable): IntArray = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888).let { bitmap ->
        drawable.mutate().setBounds(0, 0, ICON_SIZE, ICON_SIZE)
        drawable.draw(Canvas(bitmap))
        bitmapPixels(bitmap).also { bitmap.recycle() }
    }

    private fun bitmapPixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun whitePixels(drawable: Drawable) =
        com.galaxyrio.gracelauncher.ring.ringWhitePixels(pixels(drawable))

    private fun sameAlphaMask(left: IntArray, right: IntArray) = left.indices.all {
        left[it] ushr 24 == right[it] ushr 24
    }

    private companion object {
        const val ICON_SIZE = 96
        const val THEME_TINT = Color.MAGENTA
        const val WORK_PROFILE_FIXTURE_PACKAGE = "com.galaxyrio.gracelauncher.profilefixture"
    }
}
