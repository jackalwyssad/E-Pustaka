package com.example.perpustakaan2.util

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

class LibraryMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        LibraryDeviceWorker.schedule(this)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val alert = LibraryAlert.parse(message.data, uid, System.currentTimeMillis()) ?: return
        NotificationHelper.notifyEvent(this, alert)
    }
}

// WorkManager dapat mengulang pendaftaran jika HP offline saat login atau token berganti.
class LibraryDeviceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        private const val WORK = "library_device_registration"

        fun schedule(context: Context) {
            if (!EpustakaApi.configured || FirebaseAuth.getInstance().currentUser == null) return
            val request = OneTimeWorkRequestBuilder<LibraryDeviceWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
        }

        private suspend fun update(uid: String, enabled: Boolean) {
            val token = FirebaseMessaging.getInstance().token.await()
            if (FirebaseAuth.getInstance().currentUser?.uid != uid) return
            EpustakaApi().post("/library/device", JSONObject()
                .put("token", token).put("uid", uid).put("enabled", enabled))
        }

        suspend fun detach(context: Context) {
            if (!EpustakaApi.configured) return
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
            try {
                update(uid, false)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Jika logout offline, penerima tetap menolak pesan yang UID-nya berbeda.
                Log.w("LibraryDevice", "Perangkat belum bisa dilepas dari server.")
            }
        }
    }

    override suspend fun doWork(): Result {
        val user = FirebaseAuth.getInstance().currentUser ?: return Result.success()
        if (!EpustakaApi.configured) return Result.success()
        return try {
            update(user.uid, NotificationHelper.hasNotificationPermission(applicationContext))
            applicationContext.getSharedPreferences("library_push", Context.MODE_PRIVATE)
                .edit().putLong("registered", System.currentTimeMillis()).apply()
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            Log.w("LibraryDevice", "Pendaftaran notifikasi belum berhasil.")
            if (runAttemptCount < 6) Result.retry() else Result.failure()
        }
    }
}
