package com.galaxyrio.gracelauncher.assistant

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.galaxyrio.gracelauncher.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PhotoResults(photos: PhotoSession) {
    val context = LocalContext.current
    val client = remember(context) { PhotoClient(context) }
    var openFailed by remember(photos.rows) { mutableStateOf(false) }
    val label = when {
        openFailed -> R.string.photos_open_failed
        photos.status == "searching" -> R.string.photos_searching
        photos.status == "ok" && photos.rows.isEmpty() -> R.string.photos_empty
        photos.status == "ok" -> R.string.photos_matches
        photos.status == "ready" -> R.string.photos_ready
        photos.status == "absent" -> R.string.photos_absent
        photos.status == "untrusted" || photos.status == "denied" -> R.string.photos_denied
        photos.status in setOf("missing_permissions", "missing_model", "indexing") -> R.string.photos_not_ready
        photos.status == "busy" -> R.string.photos_busy
        photos.status == "invalid_request" -> R.string.photos_invalid
        else -> R.string.photos_failed
    }
    Column(Modifier.padding(horizontal = 16.dp).testTag("assistant_photo_results")) {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(photos.rows) { index, row ->
                val bitmap by produceState<android.graphics.Bitmap?>(null, row) {
                    value = withContext(Dispatchers.Default) { decodePhoto(row.jpeg) }
                }
                bitmap?.let { image ->
                    Image(image.asImageBitmap(), stringResource(R.string.photos_open, index + 1), Modifier.size(80.dp)
                        .testTag("assistant_photo_$index").clickable {
                            openFailed = !photos.canOpen(row) || !client.open(row.handle)
                        })
                }
            }
        }
    }
}
