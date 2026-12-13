package io.github.kursatkaankara.continuewatch.widget

import android.content.Context
import io.github.kursatkaankara.continuewatch.core.FrameDoc
import org.json.JSONObject
import java.io.File

/**
 * The latest still of the scene ("where you left off") shown by the widget, captured
 * on this phone or received from the Mac, plus cached YouTube thumbnails as fallback.
 */
class FrameStore(context: Context) {
    data class Meta(
        val sessionId: String,
        val videoId: String,
        val index: Int,
        val position: Double,
        val at: Long,
        val deviceName: String,
    )

    private val dir = File(context.filesDir, "frames").apply { mkdirs() }
    private val frameFile = File(dir, "frame.jpg")
    private val metaFile = File(dir, "frame.json")

    @Synchronized
    fun meta(): Meta? = try {
        if (!metaFile.exists() || !frameFile.exists()) null
        else JSONObject(metaFile.readText()).let {
            Meta(
                sessionId = it.getString("sessionId"),
                videoId = it.getString("videoId"),
                index = it.optInt("index"),
                position = it.optDouble("position", 0.0),
                at = it.optLong("at"),
                deviceName = it.optString("deviceName"),
            )
        }
    } catch (e: Exception) {
        null
    }

    fun frameFile(): File = frameFile

    /** Keeps [jpeg] unless a newer frame of the same session is already stored. */
    @Synchronized
    fun save(meta: Meta, jpeg: ByteArray): Boolean {
        if (jpeg.isEmpty()) return false
        val cur = meta()
        if (cur != null && cur.sessionId == meta.sessionId && cur.at > meta.at) return false
        val tmp = File(dir, "frame.jpg.tmp")
        tmp.writeBytes(jpeg)
        if (!tmp.renameTo(frameFile)) {
            frameFile.writeBytes(jpeg)
            tmp.delete()
        }
        metaFile.writeText(
            JSONObject()
                .put("sessionId", meta.sessionId)
                .put("videoId", meta.videoId)
                .put("index", meta.index)
                .put("position", meta.position)
                .put("at", meta.at)
                .put("deviceName", meta.deviceName)
                .toString()
        )
        return true
    }

    fun saveRemote(f: FrameDoc): Boolean {
        val jpeg = f.jpegBytes() ?: return false
        return save(Meta(f.sessionId, f.videoId, f.index, f.position, f.at, f.deviceName), jpeg)
    }

    fun thumbnailFile(videoId: String): File = File(dir, "thumb-$videoId.jpg")

    /** Removes cached thumbnails except the ones in [keep]. */
    @Synchronized
    fun pruneThumbnails(keep: Set<String>) {
        dir.listFiles { f -> f.name.startsWith("thumb-") }?.forEach { f ->
            if (f.name.removePrefix("thumb-").removeSuffix(".jpg") !in keep) f.delete()
        }
    }
}
