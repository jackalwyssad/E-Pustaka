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
import java.util.Calendar

/**
 * Helper izin, channel, deduplikasi harian, dan pembuatan notifikasi pengingat peminjaman serta antrean.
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

    // Susun pesan sisa waktu (menit untuk Baca Kilat, jam untuk reguler) lalu tampilkan notifikasi pengingat.
    fun notifyLoanDueSoon(context: Context, loan: Loan, remainingMillis: Long) {
        if (remainingMillis <= 0L) return

        val isKilat = loan.tipe == Constants.TIPE_KILAT
        val dedupKey = "loan_${loan.id}_${loan.tipe}"
        val notificationId = dedupKey.hashCode()

        val title: String
        val message: String
        if (isKilat) {
            val remainingMinutes = ((remainingMillis + 59_999L) / 60_000L).coerceAtLeast(1L)
            title = "Sesi Baca Kilat Hampir Berakhir"
            message = "Sesi kilat \"${loan.judulBuku}\" tersisa $remainingMinutes menit lagi."
        } else {
            val remainingHours = ((remainingMillis + Constants.MILLIS_PER_HOUR - 1L) / Constants.MILLIS_PER_HOUR).coerceAtLeast(1L)
            title = "Pengingat Pengembalian Buku"
            message = "Masa pinjam \"${loan.judulBuku}\" tersisa $remainingHours jam lagi."
        }

        showReminder(context, dedupKey, notificationId, title, message)
    }

    // Kirim notifikasi saat status buku yang diantre sudah berubah menjadi tersedia untuk diklaim.
    fun notifyQueueAvailable(context: Context, queue: QueueEntry) {
        val dedupKey = "queue_${queue.id}"
        val notificationId = dedupKey.hashCode()
        val title = "Buku Antrian Tersedia"
        val message = "\"${queue.judulBuku}\" sudah tersedia untuk Anda klaim sekarang."

        showReminder(context, dedupKey, notificationId, title, message)
    }

    // Kirim notifikasi sekali saja ketika buku antrean otomatis masuk ke rak pinjaman pengguna.
    fun notifyAutoBorrowedFromQueue(context: Context, queue: QueueEntry) {
        if (!hasNotificationPermission(context)) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val onceKey = "auto_borrowed_${queue.id}"
        if (prefs.getBoolean(onceKey, false)) return

        val isKilat = queue.tipe == Constants.TIPE_KILAT
        val title = if (isKilat) "Sesi Kilat Antrian Aktif" else "Buku Antrian Otomatis Dipinjam"
        val message = if (isKilat) {
            "Slot Sesi Kilat \"${queue.judulBuku}\" telah tersedia dan otomatis aktif selama 2 jam di Rak Buku Anda."
        } else {
            "\"${queue.judulBuku}\" telah dikembalikan dan otomatis masuk ke Rak Buku Anda selama 7 hari."
        }
        showReminder(
            context = context,
            dedupKey = onceKey,
            notificationId = onceKey.hashCode(),
            title = title,
            message = message,
            useOneTimeKey = true
        )
    }

    // Tampilkan notifikasi dengan deduplikasi lewat SharedPreferences (sekali kirim atau maksimal sekali per hari).
    fun showReminder(
        context: Context,
        dedupKey: String,
        notificationId: Int,
        title: String,
        message: String,
        useOneTimeKey: Boolean = false
    ) {
        if (!hasNotificationPermission(context)) return

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val todayKey = currentDayKey()
        if (useOneTimeKey) {
            if (prefs.getBoolean(dedupKey, false)) return
        } else if (prefs.getInt(dedupKey, -1) == todayKey) {
            return
        }

        ensureChannel(context)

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
            NotificationManagerCompat.from(context).notify(notificationId, notification)
            if (useOneTimeKey) {
                prefs.edit().putBoolean(dedupKey, true).apply()
            } else {
                prefs.edit().putInt(dedupKey, todayKey).apply()
            }
        } catch (_: SecurityException) {
            // Permission revoked concurrently
        }
    }

    // Hitung kunci angka unik per hari kalender (tahun + hari ke-N) untuk batas kirim harian.
    private fun currentDayKey(): Int {
        val cal = Calendar.getInstance()
        return cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
    }
}
