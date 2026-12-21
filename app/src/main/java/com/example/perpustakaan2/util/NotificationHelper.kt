package com.example.perpustakaan2.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.example.perpustakaan2.ui.MainActivity
import com.google.firebase.auth.FirebaseAuth

/**
 * Helper izin, channel, deduplikasi per kejadian, dan pembuatan notifikasi pengingat peminjaman serta antrean.
 * Terhubung ke SharedPreferences lokal (`epustaka_notification_prefs`) dan intent pembuka `MainActivity`.
 * Dipakai oleh MainActivity, LibrarySyncService, dan ReminderWorker.
 */
object NotificationHelper {

    const val CHANNEL_ID = "epustaka_reminders_v2"
    private const val CHANNEL_NAME = "Pengingat Peminjaman & Antrian"
    private const val CHANNEL_DESC = "Notifikasi pengingat batas waktu pinjaman, sesi kilat, dan ketersediaan antrian buku"
    private const val PREFS_NAME = "epustaka_notification_prefs"
    private const val KEY_PERMISSION_ASKED = "asked_post_notifications"

    // Buat channel notifikasi prioritas tinggi untuk pengingat pinjaman dan antrean pada Android 8+.
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = CHANNEL_DESC
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    // Cek izin POST_NOTIFICATIONS pada Android 13+; di versi lebih lama otomatis dianggap diizinkan.
    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    // Cek apakah dialog permintaan izin notifikasi sudah pernah ditampilkan sebelumnya.
    fun hasAskedPermission(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_PERMISSION_ASKED, false)
    }

    // Tandai di SharedPreferences bahwa izin notifikasi sudah pernah diminta.
    fun markPermissionAsked(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_PERMISSION_ASKED, true).apply()
    }

    fun notifyLoanDueSoon(context: Context, loan: Loan, remainingMillis: Long) {
        val window = if (loan.tipe == Constants.TIPE_KILAT) 15 * 60_000L else Constants.MILLIS_PER_DAY
        val threshold = minOf(window, (loan.tanggalJatuhTempo - loan.tanggalPinjam) / 2)
        if (remainingMillis !in 1..threshold) return
        notifyEvent(context, LibraryAlert(loan.userId, "due", loan.id, loan.judulBuku,
            loan.tipe == Constants.TIPE_KILAT, loan.tanggalJatuhTempo))
    }

    // Cadangan saat layar terbuka. Kunci sama dengan pesan FCM, tanpa mengulang riwayat lama.
    fun notifyRecentLoan(context: Context, loan: Loan, since: Long) {
        val due = loan.tanggalJatuhTempo
        val event = when {
            loan.status == Constants.STATUS_DIKEMBALIKAN && loan.tanggalKembali >= since ->
                if (due in 1..loan.tanggalKembali) "expired" else "returned"
            due <= System.currentTimeMillis() -> return
            loan.status == Constants.STATUS_DIPERPANJANG && loan.extendedAt >= since -> "extended"
            loan.status == Constants.STATUS_AKTIF && loan.tanggalPinjam >= since ->
                if (loan.autoQueueId.isEmpty()) "borrowed" else "auto"
            else -> return
        }
        val id = if (event == "auto") loan.autoQueueId else loan.id
        notifyEvent(context, LibraryAlert(loan.userId, event, id, loan.judulBuku,
            loan.tipe == Constants.TIPE_KILAT, due))
    }

    fun notifyQueueAvailable(context: Context, queue: QueueEntry) {
        notifyEvent(context, LibraryAlert(queue.userId, "available", queue.id, queue.judulBuku,
            queue.tipe == Constants.TIPE_KILAT, 0))
    }

    fun notifyAutoBorrowedFromQueue(context: Context, queue: QueueEntry) {
        notifyEvent(context, LibraryAlert(queue.userId, "auto", queue.id, queue.judulBuku,
            queue.tipe == Constants.TIPE_KILAT, 0))
    }

    @Synchronized
    internal fun notifyEvent(context: Context, alert: LibraryAlert) {
        if (FirebaseAuth.getInstance().currentUser?.uid != alert.uid || !hasNotificationPermission(context)) return
        val (title, message) = alert.content(System.currentTimeMillis()) ?: return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val dedupKey = alert.key
        if (prefs.contains(dedupKey)) return
        val notificationId = dedupKey.hashCode()
        ensureChannel(context)
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        ) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_book)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            manager.notify(notificationId, notification)
            prefs.edit().putBoolean(dedupKey, true).apply()
        } catch (_: SecurityException) {
            // Izin bisa dicabut saat pesan tiba.
        }
    }
}
