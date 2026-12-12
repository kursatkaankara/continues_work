package io.github.kursatkaankara.continuewatch

import android.app.Application
import android.content.Context
import io.github.kursatkaankara.continuewatch.core.KeyValueStore
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class ContinueWatchApp : Application() {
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
