package io.github.kursatkaankara.continuewatch.core

import java.net.URLDecoder
import java.util.Locale

/** Result of parsing a YouTube link: a video, a playlist or a video inside a playlist. */
data class YouTubeLink(
    val videoId: String? = null,
    val playlistId: String? = null,
    val startSeconds: Int? = null,
    val index: Int? = null,
) {
    val isPlaylist: Boolean get() = playlistId != null
}

object YouTubeLinks {
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val LIST_ID = Regex("^[A-Za-z0-9_-]{2,}$")
    private val RAW_PLAYLIST = Regex("^(PL|OL|UU|RD|FL)[A-Za-z0-9_-]{10,}$")
    private val URL_TOKEN = Regex(
        "(?i)(?<![A-Za-z0-9.-])(?:https?://)?(?:[a-z0-9-]+\\.)*(?:youtube\\.com|youtu\\.be|youtube-nocookie\\.com)(?:[/?#][^\\s]*)?"
    )
    private val TIME = Regex("^(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s?)?$")
    private const val TRAILING = ")]}.,;:!?'\"<>"

    fun parse(input: String): YouTubeLink? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (VIDEO_ID.matches(text)) return YouTubeLink(videoId = text)
        if (RAW_PLAYLIST.matches(text)) return YouTubeLink(playlistId = text)

        val token = URL_TOKEN.find(text)?.value?.trimEnd { it in TRAILING } ?: return null
        val schemeIdx = token.indexOf("://")
        val afterScheme = if (schemeIdx >= 0) token.substring(schemeIdx + 3) else token
        val hostEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) afterScheme.length else it }
        var host = afterScheme.substring(0, hostEnd).lowercase(Locale.ROOT)
        val rest = afterScheme.substring(hostEnd)
        for (prefix in listOf("www.", "m.", "music.")) {
            if (host.startsWith(prefix)) host = host.removePrefix(prefix)
        }
        val path = rest.substringBefore('#').substringBefore('?')
        val query = rest.substringBefore('#').substringAfter('?', "")
        val params = parseQuery(query)
        val segments = path.split('/').filter { it.isNotEmpty() }

        var video: String? = null
        when (host) {
            "youtu.be" -> video = segments.firstOrNull()
            "youtube.com", "youtube-nocookie.com" -> {
                val first = segments.firstOrNull()
                video = when (first) {
                    "watch" -> params["v"]
                    "shorts", "live", "embed", "v", "e" -> segments.getOrNull(1)
                    else -> null
                }
            }
            else -> return null
        }
        if (video != null && !VIDEO_ID.matches(video)) video = null
        val list = params["list"]?.takeIf { LIST_ID.matches(it) }
        if (video == null && list == null) return null

        val start = (params["t"] ?: params["start"])?.let { parseTime(it) }?.takeIf { it > 0 }
        val index = params["index"]?.toIntOrNull()
        return YouTubeLink(videoId = video, playlistId = list, startSeconds = start, index = index)
    }

    fun parseTime(s: String): Int? {
        val m = TIME.matchEntire(s.trim().lowercase(Locale.ROOT)) ?: return null
        if (m.value.isEmpty()) return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val sec = m.groupValues[3].toIntOrNull() ?: 0
        return h * 3600 + min * 60 + sec
    }

    private fun parseQuery(q: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (q.isEmpty()) return out
        for (part in q.split('&')) {
            if (part.isEmpty()) continue
            val k = part.substringBefore('=')
            val v = part.substringAfter('=', "")
            val key = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrDefault(k)
            val value = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            if (key !in out) out[key] = value
        }
        return out
    }

    fun watchUrl(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"
    fun playlistUrl(listId: String): String = "https://www.youtube.com/playlist?list=$listId"
}
