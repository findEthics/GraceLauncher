package com.galaxyrio.gracelauncher.assistant

import android.graphics.Bitmap
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** No media access or Lumen IPC: Android Bundle/image boundary checks for later device execution. */
class PhotosBoundaryTest {
    private fun jpeg(width: Int = 160): ByteArray {
        val bitmap = Bitmap.createBitmap(width, 80, Bitmap.Config.ARGB_8888)
        return try { ByteArrayOutputStream().use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)); out.toByteArray()
        } } finally { bitmap.recycle() }
    }
    private fun reply(bytes: ByteArray) = Bundle().apply {
        putInt("v", 1); putString("status", "ok"); putLong("request_id", 7L)
        putParcelableArrayList("results", arrayListOf(Bundle().apply {
            putString("handle", "a".repeat(32)); putByteArray("jpeg", bytes)
        }))
    }
    @Test fun boundedJpegAndRealBundleAccepted() {
        val client = PhotoClient(ApplicationProvider.getApplicationContext())
        assertEquals(1, client.parse(reply(jpeg()), 7L).rows.size)
    }
    @Test fun invalidImageAndOversizedDimensionsRejected() {
        val client = PhotoClient(ApplicationProvider.getApplicationContext())
        for (bytes in listOf(byteArrayOf(1, 2, 3), jpeg(161), ByteArray(24 * 1024 + 1))) {
            assertEquals("failure", client.parse(reply(bytes), 7L).status)
        }
    }
    @Test fun wrongBundleTypesAndLateRequestRejected() {
        val client = PhotoClient(ApplicationProvider.getApplicationContext())
        assertEquals("failure", client.parse(reply(jpeg()), 8L).status)
        assertEquals("failure", client.parse(reply(jpeg()).apply { putLong("v", 1L) }, 7L).status)
        assertEquals("failure", client.parse(reply(jpeg()).apply { putString("results", "not rows") }, 7L).status)
    }
}
