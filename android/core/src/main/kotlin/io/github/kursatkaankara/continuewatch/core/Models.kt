package io.github.kursatkaankara.continuewatch.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
