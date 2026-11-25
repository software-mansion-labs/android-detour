package com.swmansion.detour.experiments

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.swmansion.detour.Detour
import com.swmansion.detour.storage.DetourStorage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.Executors

// What the runtime reads from the device. Tests pass their own.
internal class ExperimentsEnvironment(
    // Runs one coroutine at a time: the runtime's state has no lock of its own.
    val dispatcher: CoroutineDispatcher,
    val io: CoroutineDispatcher,
    val http: OkHttpClient,
    val baseUrl: String,
    val storage: DetourStorage,
    val deviceId: suspend () -> String,
    val attributes: () -> DeviceAttributes,
    val debuggable: Boolean,
    val now: () -> Long,
    // Calls back when the app comes to the foreground. Returns the unsubscribe.
    val subscribeForeground: (onForeground: () -> Unit) -> (() -> Unit),
) {
    companion object {
        fun create(context: Context, config: DetourExperimentsConfig): ExperimentsEnvironment {
            val app = context.applicationContext
            return ExperimentsEnvironment(
                dispatcher = Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "DetourExperiments").apply { isDaemon = true }
                }.asCoroutineDispatcher(),
                io = Dispatchers.IO,
                http = ExperimentsHttp.client,
                baseUrl = BASE_URL,
                storage = config.storage ?: SharedPreferencesStorage(app),
                // The Detour SDK owns the id: this module reads it and never writes it.
                deviceId = { Detour.getDeviceId(app, config.storage) },
                attributes = { DeviceAttributes.read(app, config.appVersion) },
                // The module's own BuildConfig.DEBUG is always false in the published AAR, so ask the app.
                debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                now = System::currentTimeMillis,
                subscribeForeground = ::subscribeProcessForeground,
            )
        }

        // Only the transitions after it subscribes, not the start the process is already in.
        private fun subscribeProcessForeground(onForeground: () -> Unit): () -> Unit {
            val main = Handler(Looper.getMainLooper())
            var observer: LifecycleEventObserver? = null
            var removed = false
            main.post {
                if (removed) return@post
                var subscribing = true
                val added = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_START && !subscribing) onForeground()
                }
                ProcessLifecycleOwner.get().lifecycle.addObserver(added)
                subscribing = false
                observer = added
            }
            return {
                main.post {
                    removed = true
                    observer?.let { ProcessLifecycleOwner.get().lifecycle.removeObserver(it) }
                    observer = null
                }
            }
        }
    }
}

// Used when the app passes no storage. Its own file: the Detour SDK's default storage is internal.
internal class SharedPreferencesStorage(context: Context) : DetourStorage {

    private val prefs: SharedPreferences = context.getSharedPreferences("DetourExperiments", Context.MODE_PRIVATE)

    override suspend fun getItem(key: String): String? = withContext(Dispatchers.IO) { prefs.getString(key, null) }

    override suspend fun setItem(key: String, value: String) {
        withContext(Dispatchers.IO) { prefs.edit().putString(key, value).apply() }
    }

    override suspend fun removeItem(key: String) {
        withContext(Dispatchers.IO) { prefs.edit().remove(key).apply() }
    }
}
