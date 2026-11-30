package com.example.perpustakaan2.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.example.perpustakaan2.ui.MainActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

class LibrarySyncService : Service() {

    companion object {
        private const val SYNC_CHANNEL_ID = "epustaka_background_sync"
        private const val SYNC_NOTIFICATION_ID = 9001
        private const val KILAT_REMINDER_WINDOW_MS = 15L * 60_000L

        fun start(context: Context) {
            if (FirebaseAuth.getInstance().currentUser == null) return
            if (!NotificationHelper.hasNotificationPermission(context)) return
            try {
                val intent = Intent(context, LibrarySyncService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {}
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, LibrarySyncService::class.java))
            } catch (_: Exception) {}
        }
    }

    private var loansListener: ListenerRegistration? = null
    private var queueListener: ListenerRegistration? = null
    private var activeUid: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureSyncChannel()
        startForegroundNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (activeUid != uid) {
            activeUid = uid
            attachFirestoreListeners(uid)
        }
        return START_STICKY
    }

    private fun ensureSyncChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(SYNC_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    SYNC_CHANNEL_ID,
                    "Sinkronisasi Antrian & Pinjaman",
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    description = "Memantau antrian buku dan pengingat pinjaman secara real-time"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun startForegroundNotification() {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            SYNC_NOTIFICATION_ID,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, SYNC_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_book)
            .setContentTitle("E-Pustaka")
            .setContentText("Memantau antrian & pengingat peminjaman")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()

        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, SYNC_NOTIFICATION_ID, notification, serviceType)
    }

    private fun attachFirestoreListeners(uid: String) {
        clearListeners()
        val firestore = FirebaseFirestore.getInstance()

        loansListener = firestore.collection(Constants.COLLECTION_LOANS)
            .whereEqualTo("userId", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                val now = System.currentTimeMillis()
                for (doc in snapshot.documents) {
                    val loan = Loan.fromSnapshot(doc)
                    if (loan.status != Constants.STATUS_AKTIF && loan.status != Constants.STATUS_DIPERPANJANG) {
                        continue
                    }
                    val remaining = loan.tanggalJatuhTempo - now
                    if (remaining <= 0L) continue
                    val window = if (loan.tipe == Constants.TIPE_KILAT) {
                        KILAT_REMINDER_WINDOW_MS
                    } else {
                        Constants.MILLIS_PER_DAY
                    }
                    if (remaining <= window) {
                        NotificationHelper.notifyLoanDueSoon(this, loan, remaining)
                    }
                }
            }

        queueListener = firestore.collection(Constants.COLLECTION_QUEUE)
            .whereEqualTo("userId", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                for (doc in snapshot.documents) {
                    val status = doc.getString("status") ?: ""
                    val entry = QueueEntry.fromSnapshot(doc)
                    if (status == Constants.STATUS_TERSEDIA) {
                        NotificationHelper.notifyQueueAvailable(this, entry)
                    } else if (status == "dipinjam" && (doc.getLong("tanggalDipinjamOtomatis") ?: 0L) > 0L) {
                        NotificationHelper.notifyAutoBorrowedFromQueue(this, entry)
                    }
                }
            }
    }

    private fun clearListeners() {
        loansListener?.remove()
        loansListener = null
        queueListener?.remove()
        queueListener = null
    }

    override fun onDestroy() {
        super.onDestroy()
        clearListeners()
        activeUid = null
    }
}
