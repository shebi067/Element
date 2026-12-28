package com.myplayer.app.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.InterruptedIOException

/**
 * OpenTune RenewingDataSource adapted for MyPlayer's NineSecondChunkDataSource pipeline:
 * 1. Handles HTTP 429 (Too Many Requests) by honoring Retry-After or exponential backoff.
 * 2. Handles HTTP 403 / 410 expired stream URLs by invoking [renewStreamUrl]
 *    synchronously to swap in a fresh signed URL at the exact byte offset.
 */
@OptIn(UnstableApi::class)
class RenewingDataSource(
    private val upstream: DataSource,
    private val renewStreamUrl: (failedUrl: String) -> String?,
    private val isPatientHost: (url: String) -> Boolean = { true }
) : DataSource {

    companion object {
        private const val TAG = "RenewingDataSource"
        private const val BUSY_TRIES = 2
        private const val BUSY_WAIT_MS = 1_500L
        private const val BUSY_WAIT_CAP_MS = 8_000L

        private const val UA_ANDROID_VR =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        private const val UA_IOS =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        private const val UA_ANDROID =
            "com.google.android.youtube/19.29.37 (Linux; U; Android 14) gzip"
        private const val UA_WEB =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun matchingUserAgentForUrl(url: String): String = when {
            url.contains("c=ANDROID_VR", ignoreCase = true) -> UA_ANDROID_VR
            url.contains("c=IOS", ignoreCase = true) -> UA_IOS
            url.contains("c=ANDROID", ignoreCase = true) -> UA_ANDROID
            else -> UA_WEB
        }
    }

    private fun withMatchingClientHeaders(dataSpec: DataSpec): DataSpec {
        val url = dataSpec.uri.toString()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return dataSpec
        val mergedHeaders = HashMap(dataSpec.httpRequestHeaders)
        mergedHeaders["User-Agent"] = matchingUserAgentForUrl(url)
        return dataSpec.buildUpon().setHttpRequestHeaders(mergedHeaders).build()
    }

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        var currentSpec = withMatchingClientHeaders(dataSpec)
        var waits = 0
        while (true) {
            try {
                return upstream.open(currentSpec)
            } catch (e: HttpDataSource.HttpDataSourceException) {
                if (e is HttpDataSource.CleartextNotPermittedException || e.cause is InterruptedIOException) {
                    throw e
                }
                val url = currentSpec.uri.toString()
                val invalidCode = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode

                if (invalidCode == 429) {
                    val retryAfterHeader = (e as HttpDataSource.InvalidResponseCodeException)
                        .headerFields.entries
                        .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
                        ?.value?.firstOrNull()?.trim()?.toLongOrNull()?.times(1_000L)
                    val waitMs = retryAfterHeader ?: (BUSY_WAIT_MS shl waits)
                    if (waits < BUSY_TRIES && waitMs <= BUSY_WAIT_CAP_MS && isPatientHost(url)) {
                        runCatching { upstream.close() }
                        try {
                            Thread.sleep(waitMs)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw e
                        }
                        waits++
                        continue
                    }
                }

                if (invalidCode != 403 && invalidCode != 410 && invalidCode != 429) {
                    throw e
                }

                Log.w(TAG, "Stream HTTP $invalidCode on ${url.take(60)}... Attempting instant URL renewal")
                val freshUrl = renewStreamUrl(url) ?: throw e
                runCatching { upstream.close() }
                currentSpec = withMatchingClientHeaders(
                    currentSpec.buildUpon().setUri(Uri.parse(freshUrl)).build()
                )
                return upstream.open(currentSpec)
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val renewStreamUrl: (failedUrl: String) -> String?
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return RenewingDataSource(upstreamFactory.createDataSource(), renewStreamUrl)
        }
    }
}
