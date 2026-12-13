package io.github.kursatkaankara.continuewatch.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.min

/** Shared JSON configuration (see protocol/PROTOCOL.md). */
val ProtocolJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = true
}

object SessionStatus {
    const val ACTIVE = "active"
    const val COMPLETED = "completed"
    const val ENDED = "ended"
}

object SessionKind {
    const val VIDEO = "video"
    const val PLAYLIST = "playlist"
}

@Serializable
data class SessionDoc(
    val id: String,
    val kind: String = SessionKind.VIDEO,
    val title: String = "",
    val playlistId: String? = null,
    val items: List<String> = emptyList(),
    val watched: List<Int> = emptyList(),
    val status: String = SessionStatus.ACTIVE,
    val createdAt: Long = 0,
) {
    val isActive: Boolean get() = status == SessionStatus.ACTIVE && items.isNotEmpty()
}

@Serializable
data class PlaybackDoc(
    val index: Int = 0,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val playing: Boolean = false,
    val rate: Double = 1.0,
    val at: Long = 0,
    val device: String = "",
    val deviceName: String = "",
    /** The speed was picked in the player's own menu during this session (it then wins over device defaults). */
    val manualRate: Boolean = false,
)

@Serializable
data class StateDoc(
    val v: Int = 1,
    val rev: Long = 0,
    val origin: String = "",
    val session: SessionDoc? = null,
    val playback: PlaybackDoc? = null,
)

@Serializable
data class PresenceDoc(
    val device: String,
    val name: String = "",
    val platform: String = "",
    val online: Boolean = false,
    val at: Long = 0,
)

/**
 * A still of the scene a device is playing (JPEG, base64), published retained on
 * `<base>/frame/<device>`. The Android widget shows it as "where you left off".
 */
@Serializable
data class FrameDoc(
    val v: Int = 1,
    val sessionId: String = "",
    val videoId: String = "",
    val index: Int = 0,
    val position: Double = 0.0,
    val at: Long = 0,
    val device: String = "",
    val deviceName: String = "",
    val jpeg: String = "",
) {
    fun jpegBytes(): ByteArray? = try {
        java.util.Base64.getDecoder().decode(jpeg).takeIf { it.isNotEmpty() }
    } catch (e: IllegalArgumentException) {
        null
    }
}

/** Playback speeds offered by the YouTube player. */
object PlaybackRates {
    val ALL: List<Double> = listOf(0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)

    /** The closest supported speed. */
    fun normalize(rate: Double): Double = if (rate.isFinite()) ALL.minBy { abs(it - rate) } else 1.0

    /** "1x", "1,25x" (Turkish decimal comma). */
    fun label(rate: Double): String {
        val r = normalize(rate)
        val text = if (r == Math.floor(r)) r.toLong().toString() else r.toString().trimEnd('0').replace('.', ',')
        return text + "x"
    }
}

@Serializable
data class HistoryEntry(
    val sessionId: String,
    val title: String,
    val kind: String,
    val count: Int,
    val watchedCount: Int,
    val status: String,
    val finishedAt: Long,
)

object Timing {
    /** Owner publishes at least this often while playing. */
    const val HEARTBEAT_MS = 10_000L
    /** Remote position is extrapolated at most this far past its timestamp. */
    const val EXTRAPOLATE_CAP_MS = 15_000L
    /** A "playing" document older than this is treated as stale. */
    const val STALE_MS = 30_000L
    /** Wait for retained messages after subscribing before publishing our own state. */
    const val RETAINED_WAIT_MS = 2_000L
    /** Debounce for re-publishing our newer state after seeing an older one. */
    const val REPUBLISH_DEBOUNCE_MS = 1_500L
    /** Local position vs. expected position difference treated as a seek. */
    const val SEEK_THRESHOLD_S = 2.5
    /** Local start vs. remote position difference that triggers a correction. */
    const val CORRECTION_THRESHOLD_S = 3.0
    /**
     * Revision step of a commit that moves playback to this device. It outranks the
     * few commits (heartbeat, seek, ...) the previous owner may still have on the wire.
     */
    const val TAKEOVER_REV_JUMP = 10L
    /** A resume request (widget) waits at most this long for the latest shared state. */
    const val RESUME_WAIT_MS = 5_000L
}

/** Ordering of state documents: (rev, origin). */
fun compareDocs(a: StateDoc, b: StateDoc): Int {
    val r = a.rev.compareTo(b.rev)
    return if (r != 0) r else a.origin.compareTo(b.origin)
}

/**
 * Merge an incoming (newer) document with our local one. For the same session
 * the watched sets are united, a known title is kept and a finished session can
 * never become active again.
 */
fun mergeDocs(local: StateDoc?, incoming: StateDoc): StateDoc {
    val ls = local?.session ?: return incoming
    val inc = incoming.session ?: return incoming
    if (ls.id != inc.id) return incoming
    val watched = (ls.watched + inc.watched).filter { it >= 0 && it < inc.items.size }.distinct().sorted()
    val title = inc.title.ifEmpty { ls.title }
    val status = if (ls.status != SessionStatus.ACTIVE && inc.status == SessionStatus.ACTIVE) ls.status else inc.status
    return incoming.copy(session = inc.copy(watched = watched, title = title, status = status))
}

/** Best estimate of where the owner's playback is right now. */
fun estimatePosition(p: PlaybackDoc, now: Long, capMs: Long = Timing.EXTRAPOLATE_CAP_MS): Double {
    if (!p.playing) return p.position
    val elapsed = (now - p.at).coerceIn(0, capMs) / 1000.0
    val v = p.position + elapsed * p.rate
    return if (p.duration > 0) min(v, p.duration) else v
}

fun isStale(p: PlaybackDoc, now: Long): Boolean = p.playing && now - p.at > Timing.STALE_MS

fun formatTime(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
