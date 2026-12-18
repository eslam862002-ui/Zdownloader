package com.zdownloader.app

import android.app.Application
import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ZDownloaderApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val initMutex = Mutex()
    private val updateMutex = Mutex()

    @Volatile
    private var engineReadyDeferred = CompletableDeferred<Result<Unit>>()

    override fun onCreate() {
        super.onCreate()
        startEngineInit()
    }

    private fun startEngineInit() {
        val target = engineReadyDeferred
        appScope.launch {
            val result = try {
                YoutubeDL.getInstance().init(applicationContext)
                FFmpeg.getInstance().init(applicationContext)
                Result.success(Unit)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize engine", t)
                Result.failure(t)
            }
            target.complete(result)
        }
    }

    suspend fun awaitEngineReady(): Result<Unit> {
        val current = engineReadyDeferred.await()
        if (current.isSuccess) return current

        return initMutex.withLock {
            val latest = engineReadyDeferred.await()
            if (latest.isSuccess) {
                latest
            } else {
                val retry = CompletableDeferred<Result<Unit>>()
                engineReadyDeferred = retry
                val result = try {
                    YoutubeDL.getInstance().init(applicationContext)
                    FFmpeg.getInstance().init(applicationContext)
                    Result.success(Unit)
                } catch (t: Throwable) {
                    Log.e(TAG, "Retry initialization failed", t)
                    Result.failure(t)
                }
                retry.complete(result)
                result
            }
        }
    }

    suspend fun autoUpdateYtDlpIfNeeded(onStatus: (String) -> Unit): Boolean {
        return updateMutex.withLock {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastUpdate = prefs.getLong(KEY_LAST_UPDATE_MS, 0L)
            val now = System.currentTimeMillis()
            if (lastUpdate > 0L && now - lastUpdate < AUTO_UPDATE_INTERVAL_MS) {
                return@withLock false
            }

            onStatus("جاري تحديث محرك التحميل لأحدث نسخة...")
            val updated = try {
                updateYtDlpInternal()
                prefs.edit().putLong(KEY_LAST_UPDATE_MS, now).apply()
                true
            } catch (t: Throwable) {
                Log.w(TAG, "Auto-update skipped due to error: ${t.message}")
                false
            }
            updated
        }
    }

    fun updateYtDlpNow(): YoutubeDL.UpdateStatus? {
        val status = updateYtDlpInternal()
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_UPDATE_MS, System.currentTimeMillis())
            .apply()
        return status
    }

    private fun updateYtDlpInternal(): YoutubeDL.UpdateStatus? {
        return try {
            YoutubeDL.getInstance().updateYoutubeDL(
                applicationContext,
                YoutubeDL.UpdateChannel.NIGHTLY
            )
        } catch (nightlyErr: Throwable) {
            Log.w(TAG, "Nightly update failed, falling back to stable: ${nightlyErr.message}")
            YoutubeDL.getInstance().updateYoutubeDL(
                applicationContext,
                YoutubeDL.UpdateChannel.STABLE
            )
        }
    }

    companion object {
        private const val TAG = "ZDownloaderApp"
        private const val PREFS_NAME = "zdownloader_prefs"
        private const val KEY_LAST_UPDATE_MS = "last_ytdlp_update_ms"
        private const val AUTO_UPDATE_INTERVAL_MS = 3L * 24L * 60L * 60L * 1000L
    }
}
