package io.github.kursatkaankara.continuewatch.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Fetches titles through YouTube's public oEmbed endpoint (no API key needed). */
class OEmbedTitleFetcher(private val http: OkHttpClient) : TitleFetcher {
    override suspend fun videoTitle(videoId: String): String? = fetch(YouTubeLinks.watchUrl(videoId))

    override suspend fun playlistTitle(listId: String): String? = fetch(YouTubeLinks.playlistUrl(listId))

    private suspend fun fetch(target: String): String? = withContext(Dispatchers.IO) {
        try {
            val url = "https://www.youtube.com/oembed".toHttpUrl().newBuilder()
                .addQueryParameter("url", target)
                .addQueryParameter("format", "json")
                .build()
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string() ?: return@use null
                ProtocolJson.parseToJsonElement(body).jsonObject["title"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            null
        }
    }
}
