package com.example.perpustakaan2.util

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

/**
 * Worker periodik WorkManager (tiap 15 menit saat online) sebagai cadangan pengingat pinjaman dan antrean.
 * Terhubung ke Firebase Auth, koleksi Firestore `loans` dan `queue`, serta `NotificationHelper`.
 * Dijadwalkan dari MainActivity untuk melengkapi LibrarySyncService saat aplikasi sedang tidak aktif.
 */
class ReminderWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val UNIQUE_WORK_NAME = "epustaka_background_reminders"
        private const val KILAT_REMINDER_WINDOW_MS = 15L * 60_000L

        // Daftarkan pekerjaan periodik unik setiap 15 menit yang hanya berjalan ketika koneksi internet aktif.
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<ReminderWorker>(
                15, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }

    // Ambil pinjaman dan antrean milik pengguna yang sedang login lalu picu notifikasi pengingat yang relevan.
    override suspend fun doWork(): Result {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return Result.success()
        if (!NotificationHelper.hasNotificationPermission(applicationContext)) {
            return Result.success()
        }

        val firestore = FirebaseFirestore.getInstance()
        val now = System.currentTimeMillis()
        val prefs = applicationContext.getSharedPreferences("library_push", Context.MODE_PRIVATE)
        if (now - prefs.getLong("registered", 0L) > 7 * Constants.MILLIS_PER_DAY) {
            LibraryDeviceWorker.schedule(applicationContext)
        }

        // Cek pinjaman aktif yang tersisa kurang dari 15 menit (kilat) atau 24 jam (reguler).
        try {
            val loanDocs = firestore.collection(Constants.COLLECTION_LOANS)
                .whereEqualTo("userId", uid)
                .get()
                .await()

            for (doc in loanDocs.documents) {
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
                    NotificationHelper.notifyLoanDueSoon(applicationContext, loan, remaining)
                }
            }
        } catch (_: Exception) {}

        // Cek perubahan status antrean menjadi tersedia atau sudah dipinjam otomatis.
        try {
            val queueDocs = firestore.collection(Constants.COLLECTION_QUEUE)
                .whereEqualTo("userId", uid)
                .get()
                .await()

            for (doc in queueDocs.documents) {
                val status = doc.getString("status") ?: ""
                val entry = QueueEntry.fromSnapshot(doc)
                if (status == Constants.STATUS_TERSEDIA) {
                    NotificationHelper.notifyQueueAvailable(applicationContext, entry)
                } else if (status == "dipinjam" && (doc.getLong("tanggalDipinjamOtomatis") ?: 0L) >= now - Constants.MILLIS_PER_HOUR) {
                    NotificationHelper.notifyAutoBorrowedFromQueue(applicationContext, entry)
                }
            }
        } catch (_: Exception) {}

        return Result.success()
    }
}
