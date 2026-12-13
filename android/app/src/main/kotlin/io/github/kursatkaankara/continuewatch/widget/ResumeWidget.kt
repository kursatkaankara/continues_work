package io.github.kursatkaankara.continuewatch.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import io.github.kursatkaankara.continuewatch.ContinueWatchApp
import io.github.kursatkaankara.continuewatch.MainActivity
import io.github.kursatkaankara.continuewatch.R
import io.github.kursatkaankara.continuewatch.core.Coordinator
import io.github.kursatkaankara.continuewatch.core.PlaybackDoc
import io.github.kursatkaankara.continuewatch.core.ProtocolJson
import io.github.kursatkaankara.continuewatch.core.SessionDoc
import io.github.kursatkaankara.continuewatch.core.SessionKind
import io.github.kursatkaankara.continuewatch.core.StateDoc
import io.github.kursatkaankara.continuewatch.core.estimatePosition
import io.github.kursatkaankara.continuewatch.core.formatTime
import io.github.kursatkaankara.continuewatch.core.isStale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.Request
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Home screen widget: the scene where you left off; a tap continues watching on this phone. */
class ResumeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetRenderer.requestUpdate(context, delayMs = 0)
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        WidgetRenderer.requestUpdate(context, delayMs = 0)
    }

    override fun onEnabled(context: Context) {
        WidgetSync.schedule(context, now = true)
    }

    override fun onDisabled(context: Context) {
        WidgetSync.cancel(context)
    }
}

/** Builds the widget from the stored state document, the latest scene frame and thumbnails. */
object WidgetRenderer {
    const val ACTION_RESUME = "io.github.kursatkaankara.continuewatch.action.RESUME"
    private const val TAG = "ContinueWatch"
    private const val BITMAP_MAX_WIDTH = 640

    private val lock = Any()
    private var pending: Job? = null
    private val mutex = Mutex()

    private class Model(
        val session: SessionDoc,
        val playback: PlaybackDoc?,
        val index: Int,
        val videoId: String,
        val title: String,
        val mine: Boolean,
    )

    /** Re-renders all widgets after [delayMs] (later requests replace earlier ones). */
    fun requestUpdate(context: Context, delayMs: Long = 1_500) {
        val app = context.applicationContext as ContinueWatchApp
        synchronized(lock) {
            pending?.cancel()
            pending = app.ioScope.launch {
                delay(delayMs)
                update(app)
            }
        }
    }

    fun widgetIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, ResumeWidget::class.java))

    suspend fun update(app: ContinueWatchApp) {
        mutex.withLock {
            val ids = widgetIds(app)
            if (ids.isEmpty()) return
            val model = load(app)
            val picture = model?.let { picture(app, it) }
            // Large bitmaps can exceed the binder limit on some launchers: retry smaller.
            for (maxWidth in intArrayOf(BITMAP_MAX_WIDTH, 320)) {
                try {
                    AppWidgetManager.getInstance(app).updateAppWidget(ids, build(app, model, picture?.let { fit(it, maxWidth) }))
                    return
                } catch (e: RuntimeException) {
                    Log.w(TAG, "widget update failed at ${maxWidth}px", e)
                }
            }
        }
    }

    private fun load(app: ContinueWatchApp): Model? {
        val store = app.store
        val doc = store.get(Coordinator.KEY_STATE)?.let {
            runCatching { ProtocolJson.decodeFromString(StateDoc.serializer(), it) }.getOrNull()
        } ?: return null
        val s = doc.session?.takeIf { it.isActive } ?: return null
        val pb = doc.playback
        val index = (pb?.index ?: 0).coerceIn(0, s.items.size - 1)
        val videoId = s.items[index]
        val titles = store.get(Coordinator.KEY_TITLES)?.let {
            runCatching { ProtocolJson.decodeFromString(MapSerializer(String.serializer(), String.serializer()), it) }.getOrNull()
        } ?: emptyMap()
        val title = titles[videoId] ?: s.title.ifEmpty { "YouTube videosu" }
        val mine = pb != null && pb.device == store.get(Coordinator.KEY_DEVICE_ID)
        return Model(s, pb, index, videoId, title, mine)
    }

    /** The scene frame of the current video if there is one, else its YouTube thumbnail. */
    private fun picture(app: ContinueWatchApp, m: Model): Bitmap? {
        val frames = app.frames
        val meta = frames.meta()
        if (meta != null && meta.sessionId == m.session.id && meta.videoId == m.videoId) {
            decode(frames.frameFile().path)?.let { return it }
        }
        val thumb = frames.thumbnailFile(m.videoId)
        if (!thumb.exists()) {
            frames.pruneThumbnails(setOf(m.videoId))
            downloadThumbnail(app, m.videoId)?.let { thumb.writeBytes(it) }
        }
        return if (thumb.exists()) decode(thumb.path) else null
    }

    /** hqdefault.jpg is 4:3 with black bars around 16:9 videos: keep the middle 16:9 band. */
    private fun downloadThumbnail(app: ContinueWatchApp, videoId: String): ByteArray? = try {
        val req = Request.Builder().url("https://i.ytimg.com/vi/$videoId/hqdefault.jpg").build()
        app.http.newCall(req).execute().use { resp ->
            val bytes = resp.body?.bytes()
            if (!resp.isSuccessful || bytes == null) return null
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val h = min(bmp.height, (bmp.width * 9.0 / 16).roundToInt())
            val band = Bitmap.createBitmap(bmp, 0, (bmp.height - h) / 2, bmp.width, h)
            ByteArrayOutputStream().also { band.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
        }
    } catch (e: Exception) {
        Log.w(TAG, "thumbnail download failed: $e")
        null
    }

    private fun decode(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= BITMAP_MAX_WIDTH) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun fit(b: Bitmap, maxWidth: Int): Bitmap {
        if (b.width <= maxWidth) return b
        val h = max(1, (b.height.toDouble() * maxWidth / b.width).roundToInt())
        return Bitmap.createScaledBitmap(b, maxWidth, h, true)
    }

    private fun build(app: ContinueWatchApp, m: Model?, picture: Bitmap?): RemoteViews {
        val v = RemoteViews(app.packageName, R.layout.widget_resume)
        if (picture != null) v.setImageViewBitmap(R.id.widget_image, picture)
        else v.setImageViewResource(R.id.widget_image, R.drawable.widget_placeholder)
        if (m == null) {
            v.setTextViewText(R.id.widget_title, app.getString(R.string.widget_empty_title))
            v.setTextViewText(R.id.widget_time, app.getString(R.string.widget_empty_text))
            v.setTextViewText(R.id.widget_owner, "")
            v.setViewVisibility(R.id.widget_progress, View.GONE)
            v.setViewVisibility(R.id.widget_play, View.GONE)
        } else {
            val now = System.currentTimeMillis()
            val pb = m.playback
            val pos = pb?.let { estimatePosition(it, now) } ?: 0.0
            val dur = pb?.duration ?: 0.0
            v.setTextViewText(R.id.widget_title, m.title)
            v.setTextViewText(R.id.widget_time, formatTime(pos) + if (dur > 0) " / " + formatTime(dur) else "")
            val owner = when {
                pb == null -> ""
                m.mine -> app.getString(R.string.widget_this_phone)
                else -> pb.deviceName.ifEmpty { app.getString(R.string.widget_other_device) } +
                    if (pb.playing && !isStale(pb, now)) " ▶" else ""
            }
            val list = if (m.session.kind == SessionKind.PLAYLIST) "${m.index + 1}/${m.session.items.size} · " else ""
            v.setTextViewText(R.id.widget_owner, list + owner)
            v.setViewVisibility(R.id.widget_progress, if (dur > 0) View.VISIBLE else View.INVISIBLE)
            v.setProgressBar(R.id.widget_progress, 1000, if (dur > 0) (pos / dur * 1000).roundToInt().coerceIn(0, 1000) else 0, false)
            v.setViewVisibility(R.id.widget_play, View.VISIBLE)
        }
        val intent = Intent(app, MainActivity::class.java)
            .setAction(if (m != null) ACTION_RESUME else Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(app, if (m != null) 1 else 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        v.setOnClickPendingIntent(android.R.id.background, pi)
        return v
    }
}
