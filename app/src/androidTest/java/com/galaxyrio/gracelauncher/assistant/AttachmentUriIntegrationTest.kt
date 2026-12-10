package com.galaxyrio.gracelauncher.assistant

import android.net.Uri
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.OpenableColumns
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentUriIntegrationTest {
    @Test
    fun contentResolverRequiresGrantThenStagesGrantedBytes() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        val targetContext = instrumentation.targetContext
        val id = "attachment-${UUID.randomUUID()}"
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4)
        val uri = Uri.Builder()
            .scheme("content")
            .authority(AttachmentUriTestProvider.AUTHORITY)
            .appendPath(id)
            .appendQueryParameter("type", "image/png")
            .appendQueryParameter("name", "shared.png")
            .build()
        val intake = AttachmentIntake(targetContext)
        var primaryFailure: Throwable? = null

        try {
            AttachmentUriTestProvider.createFixture(testContext, id, bytes)
            val queryFailure = runCatching {
                testContext.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { }
            }.exceptionOrNull()
            assertTrue("query requires an explicit URI read grant", queryFailure is SecurityException)
            val openFailure = runCatching {
                testContext.contentResolver.openFileDescriptor(uri, "r")?.use { }
            }.exceptionOrNull()
            assertTrue("openFile requires an explicit URI read grant", openFailure is SecurityException)

            val denied = intake.stage(uri.toString())
            assertTrue(denied is AttachmentIntakeResult.Rejected)
            assertNull(intake.active)

            AttachmentUriTestProvider.grantReadPermission(testContext, uri)
            val readPermission = targetContext.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val granted = intake.stage(uri.toString())
            assertTrue("granted intake=$granted; permission=$readPermission; provider [type,query,open,uid,pid]=${AttachmentUriTestProvider.trace(testContext, id)}", granted is AttachmentIntakeResult.Staged)
            assertEquals("explicit target UID read grant", PackageManager.PERMISSION_GRANTED,
                readPermission)
            assertEquals("granted resolver MIME", "image/png", targetContext.contentResolver.getType(uri))
            targetContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                assertTrue("granted resolver metadata", it.moveToFirst())
                assertEquals("shared.png", it.getString(0))
            } ?: error("granted metadata cursor missing")
            targetContext.contentResolver.openInputStream(uri)?.use {
                assertArrayEquals("granted resolver bytes", bytes, it.readBytes())
            } ?: error("granted input missing")
            val staged = (granted as AttachmentIntakeResult.Staged).attachment
            assertArrayEquals(bytes, staged.file.readBytes())
            assertNotNull(intake.active)
            assertFalse(staged.file.name.contains("shared"))
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            cleanupAttachmentUriAfterFailure(
                primaryFailure,
                { AttachmentUriTestProvider.revokeReadPermission(testContext, uri) },
                { intake.close() },
                { AttachmentUriTestProvider.deleteFixture(testContext, id) },
            )
        }
    }
}
