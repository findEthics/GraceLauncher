package com.galaxyrio.gracelauncher.assistant

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.lifecycle.ViewModelProvider
import com.galaxyrio.gracelauncher.MainActivity
import com.galaxyrio.gracelauncher.ShareToGraceActivity
import com.galaxyrio.gracelauncher.ui.LauncherViewModel
import java.util.UUID
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

/** Real activity/relay/composer path; synthetic external-provider bytes, no model invocation. */
class AttachmentShareIntentSmokeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun grantedActionSendStagesInRealComposerWithoutSubmitting() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        val targetContext = instrumentation.targetContext
        assertTrue("use the existing enabled assistant; never change preferences",
            targetContext.getSharedPreferences("offline_assistant", 0).getBoolean("enabled", false))
        val id = "attachment-${UUID.randomUUID()}"
        val name = "grace-uri-share-smoke.txt"
        val uri = Uri.Builder().scheme("content").authority(AttachmentUriTestProvider.AUTHORITY)
            .appendPath(id).appendQueryParameter("type", "text/plain")
            .appendQueryParameter("name", name).build()
        var primaryFailure: Throwable? = null
        try {
            targetContext.startActivity(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.waitForIdleSync()
            AttachmentUriTestProvider.createFixture(testContext, id, "Synthetic share smoke only.".toByteArray())
            AttachmentUriTestProvider.grantReadPermission(testContext, uri)
            targetContext.startActivity(Intent(targetContext, ShareToGraceActivity::class.java)
                .setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .apply { clipData = ClipData.newRawUri("Synthetic share", uri) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            compose.waitUntil(10_000) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(name).assertIsDisplayed()
            compose.onNodeWithTag("assistant_attachment_preview").assertIsDisplayed()
            compose.onNodeWithTag("assistant_attachment_progress").assertDoesNotExist()
            compose.onNodeWithTag("assistant_attachment_notice").assertDoesNotExist()
            compose.runOnIdle {
                val chat = ViewModelProvider(resumedHome())[LauncherViewModel::class.java].assistant.chat
                assertNotNull(chat.attachment)
                assertTrue("sharing must not submit a turn", chat.turns.isEmpty())
                assertEquals("", chat.draft)
            }
            compose.onNodeWithTag("assistant_attachment_remove").performClick()
            compose.onNodeWithTag("assistant_attachment_preview").assertDoesNotExist()
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try {
                compose.runOnIdle { resumedHome().onBackPressedDispatcher.onBackPressed() }
                AttachmentUriTestProvider.revokeReadPermission(testContext, uri)
                AttachmentUriTestProvider.deleteFixture(testContext, id)
            } catch (cleanup: Throwable) {
                if (primaryFailure == null) throw cleanup else primaryFailure.addSuppressed(cleanup)
            }
        }
    }

    // Main is a singleTask HOME activity whose Back moves its task; ActivityScenario.close cannot own it here.
    private fun resumedHome(): MainActivity = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().single()
}
