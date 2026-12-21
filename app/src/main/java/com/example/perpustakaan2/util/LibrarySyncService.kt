package com.example.perpustakaan2.util

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.ui.MainActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service untuk memantau pinjaman dan antrean pengguna secara realtime di latar belakang.
 * Terhubung ke koleksi Firestore `loans` dan `queue`, `LoanRepository`, `NotificationHelper`, serta `MainActivity`.
 * Dipicu dari MainActivity saat pengguna aktif, dihentikan saat logout di ProfileFragment, dan terdaftar di AndroidManifest.xml.
 */
class LibrarySyncService : Service() {

    companion object {
        private const val SYNC_CHANNEL_ID = "epustaka_background_sync_v2"
        private const val SYNC_NOTIFICATION_ID = 9001
        private const val KILAT_REMINDER_WINDOW_MS = 15L * 60_000L

        // Jalankan foreground service hanya jika pengguna sudah login dan izin notifikasi sudah diberikan.
        fun start(context: Context) {
            if (EpustakaApi.configured || FirebaseAuth.getInstance().currentUser == null) return
            if (!NotificationHelper.hasNotificationPermission(context)) return
            try {
                val intent = Intent(context, LibrarySyncService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {}
        }

        // Hentikan service sinkronisasi, biasanya dipanggil saat pengguna keluar dari akun.
        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, LibrarySyncService::class.java))
            } catch (_: Exception) {}
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loanRepository = LoanRepository()
    private var loansListener: ListenerRegistration? = null
    private var queueListener: ListenerRegistration? = null
    private var activeUid: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    // Siapkan channel notifikasi lalu segera tampilkan notifikasi foreground agar service tidak dihentikan sistem.
    override fun onCreate() {
        super.onCreate()
        ensureSyncChannel()
        startForegroundNotification()
    }

    // Pasang listener Firestore untuk UID yang sedang login; hentikan service jika sesi sudah kosong.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid == null || EpustakaApi.configured) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (activeUid != uid) {
            activeUid = uid
            attachFirestoreListeners(uid)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (FirebaseAuth.getInstance().currentUser == null) return

        // Jadwalkan restart service segera jika user menutup aplikasi dari Recent Apps
        try {
            val restartIntent = Intent(applicationContext, LibrarySyncService::class.java)
            val pendingIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(
                    applicationContext,
                    SYNC_NOTIFICATION_ID + 1,
                    restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                PendingIntent.getService(
                    applicationContext,
                    SYNC_NOTIFICATION_ID + 1,
                    restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + 1500L,
                pendingIntent
            )
        } catch (_: Exception) {}
    }

    // Buat notification channel berprioritas rendah khusus indikator foreground service di Android 8+.
    private fun ensureSyncChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(SYNC_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    SYNC_CHANNEL_ID,
                    "Sinkronisasi Antrian & Pinjaman",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Memantau antrian buku dan pengingat pinjaman secara real-time"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    // Tampilkan notifikasi senyap permanen dengan tipe dataSync yang membuka MainActivity saat diketuk.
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
            .setContentTitle("E-Pustaka Aktif")
            .setContentText("Memantau antrian & pengingat peminjaman")
            .setPriority(NotificationCompat.PRIORITY_LOW)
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

    // Pasang snapshot listener ke koleksi loans dan queue untuk auto-return serta notifikasi pengingat.
    private fun attachFirestoreListeners(uid: String) {
        clearListeners()
        val firestore = FirebaseFirestore.getInstance()

        // Pantau pinjaman aktif: kembalikan otomatis jika lewat tenggat, atau kirim pengingat jika hampir habis.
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
                    if (loan.tanggalJatuhTempo in 1..now) {
                        serviceScope.launch {
                            try { loanRepository.returnBook(loan.id) } catch (_: Exception) {}
                        }
                        continue
                    }
                    val remaining = loan.tanggalJatuhTempo - now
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

        // Pantau antrean: beri tahu pengguna saat buku siap diklaim atau otomatis terpinjam dari antrean.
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

    // Lepas semua listener Firestore agar tidak bocor saat ganti akun atau service berhenti.
    private fun clearListeners() {
        loansListener?.remove()
        loansListener = null
        queueListener?.remove()
        queueListener = null
    }

    // Bersihkan listener dan batalkan coroutine scope saat service dihentikan.
    override fun onDestroy() {
        super.onDestroy()
        clearListeners()
        serviceScope.cancel()
        activeUid = null
    }
}
