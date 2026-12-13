package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.*

/** Posts one credential-free Tavily request body and returns the raw response body. Frozen port (harness-loop). */
internal typealias TavilyTransport = suspend (requestJson: String) -> String

/** Default transport: the API key is added here only, never in the request JSON. No redirects or retries. */
internal suspend fun httpTavilyTransport(requestJson: String): String {
    if (BuildConfig.TAVILY_API_KEY.isBlank()) throw WebSearchFailure(WebSearchFailure.Reason.KEY)
    try {
        return withTimeout(20_000) {
            withContext(Dispatchers.IO) {
                val connection = URL("https://api.tavily.com/search").openConnection() as HttpURLConnection
                coroutineScope {
                    // Interrupt an in-flight socket on Stop/Back, not just after its read timeout.
                    val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally { connection.disconnect() }
                    }
                    try {
                        connection.apply {
                            requestMethod = "POST"; doOutput = true; instanceFollowRedirects = false
                            connectTimeout = 10_000; readTimeout = 10_000
                            setRequestProperty("Authorization", "Bearer ${BuildConfig.TAVILY_API_KEY}")
                            setRequestProperty("Content-Type", "application/json")
                        }
                        val body = requestJson.toByteArray(Charsets.UTF_8)
                        connection.setFixedLengthStreamingMode(body.size)
                        connection.outputStream.use { it.write(body) }
                        when (connection.responseCode) {
                            200 -> Unit
                            401 -> throw WebSearchFailure(WebSearchFailure.Reason.KEY)
                            429, 432, 433, 434 -> throw WebSearchFailure(WebSearchFailure.Reason.LIMIT)
                            else -> throw WebSearchFailure(WebSearchFailure.Reason.NETWORK)
                        }
                        val bytes = connection.inputStream.use { input ->
                            val buffer = ByteArray(TavilySearch.MAX_RESPONSE_BYTES + 1)
                            var size = 0
                            while (size < buffer.size) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer, size, buffer.size - size)
                                if (count < 0) break
                                size += count
                            }
                            buffer.copyOf(size)
                        }
                        if (bytes.size > TavilySearch.MAX_RESPONSE_BYTES) throw WebSearchFailure(WebSearchFailure.Reason.RESULTS)
                        String(bytes, Charsets.UTF_8)
                    } finally { cancellation.cancel(); connection.disconnect() }
                }
            }
        }
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        throw WebSearchFailure(WebSearchFailure.Reason.NETWORK)
    }
    catch (e: CancellationException) { throw e }
    catch (e: WebSearchFailure) { throw e }
    catch (_: Exception) { throw WebSearchFailure(WebSearchFailure.Reason.NETWORK) }
}
