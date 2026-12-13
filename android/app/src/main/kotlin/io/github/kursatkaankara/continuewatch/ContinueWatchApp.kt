package io.github.kursatkaankara.continuewatch

import android.app.Application
import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.kursatkaankara.continuewatch.core.KeyValueStore
import io.github.kursatkaankara.continuewatch.widget.FrameStore
import io.github.kursatkaankara.continuewatch.widget.WidgetSync
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

/** Whether the main activity is visible (it then keeps its own connection). */
object AppVisibility {
    @Volatile
    var foreground = false
}

class ContinueWatchApp : Application() {
    /** Background work that outlives a screen (widget rendering, file IO). */
    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val frames: FrameStore by lazy { FrameStore(this) }

    override fun onCreate() {
        super.onCreate()
        // After an update the periodic widget refresh must be scheduled again.
        if (WidgetSync.hasWidgets(this)) WidgetSync.schedule(this, now = false)
    }

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS) // long-lived WebSockets
            .build()
    }

    val store: KeyValueStore by lazy { PrefsStore(this) }
}

class PrefsStore(context: Context) : KeyValueStore {
    private val prefs = context.getSharedPreferences("continue_watch", Context.MODE_PRIVATE)

    override fun get(key: String): String? = prefs.getString(key, null)

    override fun put(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
}

/** The name other devices show for this phone until the user picks one. */
fun defaultDeviceName(context: Context): String {
    val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    } else {
        null
    }
    return name?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android"
}
