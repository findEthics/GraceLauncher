package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.*

/** GETs one already validated Wikipedia API URL and returns at most [maxDecodedBytes] of UTF-8 text. Frozen port (harness-loop). */
internal typealias WikipediaTransport = suspend (url: String, maxDecodedBytes: Int) -> String

/** Default transport: today's `HttpURLConnection` behavior, timeouts and identifying User-Agent. */
internal suspend fun httpWikipediaTransport(url: String, maxDecodedBytes: Int): String = withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    coroutineScope {
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { connection.disconnect() }
        }
        try {
            connection.apply {
                requestMethod = "GET"; instanceFollowRedirects = false
                connectTimeout = 10_000; readTimeout = 10_000
                setRequestProperty("User-Agent", "GraceLauncher/${BuildConfig.VERSION_NAME} (Wikipedia grounded answers; https://github.com/Galaxy-rio/GraceLauncher/blob/master/README.md)")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Accept-Encoding", "identity")
            }
            if (connection.responseCode != 200) throw WebSearchFailure(WebSearchFailure.Reason.NETWORK)
            val input = when (connection.contentEncoding?.lowercase(Locale.ROOT)) {
                null, "identity" -> connection.inputStream
                "gzip" -> GZIPInputStream(connection.inputStream)
                else -> throw WebSearchFailure(WebSearchFailure.Reason.RESULTS)
            }
            val bytes = input.use {
                val buffer = ByteArray(maxDecodedBytes + 1)
                var size = 0
                while (size < buffer.size) {
                    currentCoroutineContext().ensureActive()
                    val count = it.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    size += count
                }
                if (size > maxDecodedBytes) throw WebSearchFailure(WebSearchFailure.Reason.RESULTS)
                buffer.copyOf(size)
            }
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } finally { cancellation.cancel(); connection.disconnect() }
    }
}
