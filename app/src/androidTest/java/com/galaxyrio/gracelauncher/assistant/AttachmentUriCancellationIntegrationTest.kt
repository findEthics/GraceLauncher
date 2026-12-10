package com.galaxyrio.gracelauncher.assistant

import android.net.Uri
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentUriCancellationIntegrationTest {
    @Test
    fun cancelledDelayedProviderReadAllowsCleanReplacement() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        val targetContext = instrumentation.targetContext
        val slowId = "attachment-${UUID.randomUUID()}"
        val goodId = "attachment-${UUID.randomUUID()}"
        val slowUri = fixtureUri(slowId, delayMillis = 1_500L)
        val goodUri = fixtureUri(goodId)
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4)
        val intake = AttachmentIntake(targetContext)
        var delayedRead: Deferred<AttachmentIntakeResult>? = null
        var primaryFailure: Throwable? = null
        val gracePid = Process.myPid()

        try {
            AttachmentUriTestProvider.createFixture(testContext, slowId, bytes)
            AttachmentUriTestProvider.createFixture(testContext, goodId, bytes)
            AttachmentUriTestProvider.grantReadPermission(testContext, slowUri)
            AttachmentUriTestProvider.grantReadPermission(testContext, goodUri)
            val readPermission = targetContext.checkUriPermission(slowUri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)

            val read = async(Dispatchers.IO) { intake.stage(slowUri.toString()) }
            delayedRead = read
            var providerPid: Int? = null
            withTimeout(5_000) {
                while (providerPid == null) {
                    providerPid = AttachmentUriTestProvider.providerPid(testContext, slowId)
                    if (providerPid == null) {
                        if (read.isCompleted) {
                            error("delayed intake=${read.await()}; permission=$readPermission; provider [type,query,open,uid,pid]=${AttachmentUriTestProvider.trace(testContext, slowId)}")
                        }
                        delay(10)
                    }
                }
            }
            assertTrue("the resolver read must cross a process boundary", providerPid != gracePid)
            assertEquals("explicit target UID read grant", PackageManager.PERMISSION_GRANTED, readPermission)
            assertFalse("cancel while the provider's bounded delay is active", read.isCompleted)

            withTimeout(5_000) { read.cancelAndJoin() }
            assertTrue(read.isCancelled)
            assertNull(intake.active)
            assertEquals("cancellation must leave Grace's main process alive", gracePid, Process.myPid())

            val replacement = withTimeout(5_000) { intake.stage(goodUri.toString()) }
            assertTrue("replacement intake=$replacement; provider [type,query,open,uid,pid]=${AttachmentUriTestProvider.trace(testContext, goodId)}", replacement is AttachmentIntakeResult.Staged)
            val staged = (replacement as AttachmentIntakeResult.Staged).attachment
            assertArrayEquals(bytes, staged.file.readBytes())
            assertEquals(staged, intake.active)

            val session = checkNotNull(staged.file.parentFile)
            val stagedFiles = session.listFiles().orEmpty()
                .filter { it.name.startsWith("stage-") }
                .map { it.name }
                .toSet()
            assertEquals("only the replacement may remain staged", setOf(staged.file.name), stagedFiles)

            intake.close()
            assertFalse("closing the intake removes its owned session", session.exists())
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            cleanupAttachmentUriAfterFailure(
                primaryFailure,
                { delayedRead?.cancel() },
                { intake.close() },
                { delayedRead?.let { withTimeoutOrNull(5_000) { it.join() } } },
                { AttachmentUriTestProvider.revokeReadPermission(testContext, slowUri) },
                { AttachmentUriTestProvider.revokeReadPermission(testContext, goodUri) },
                { AttachmentUriTestProvider.deleteFixture(testContext, slowId) },
                { AttachmentUriTestProvider.deleteFixture(testContext, goodId) },
            )
        }
    }

    private fun fixtureUri(id: String, delayMillis: Long? = null): Uri = Uri.Builder()
        .scheme("content")
        .authority(AttachmentUriTestProvider.AUTHORITY)
        .appendPath(id)
        .appendQueryParameter("type", "image/png")
        .appendQueryParameter("name", "shared.png")
        .apply {
            if (delayMillis != null) {
                appendQueryParameter(AttachmentUriTestProvider.DELAY_PARAMETER, delayMillis.toString())
            }
        }
        .build()
}
