package com.example.perpustakaan2.util

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.storage.StorageException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

// Exception khusus yang pesannya sudah aman dan siap ditampilkan langsung ke pengguna.
internal open class UserMessage(message: String) : Exception(message)

/**
 * Kumpulan konstanta aturan peminjaman, nama koleksi Firestore, status/role, dan penerjemah error global.
 * Terhubung ke hampir seluruh repository, adapter, service, worker, serta Activity dan Fragment di aplikasi.
 */
object Constants {
    // Aturan durasi pinjam, batas kuota aktif, persentase cuplikan, dan rumus stok dinamis.
    const val MASA_PINJAM_HARI = 7
    const val MASA_PERPANJANG_HARI = 3
    const val MASA_SESI_KILAT_JAM = 2
    const val BATAS_PINJAM_AKTIF = 3
    const val BATAS_KONFIRMASI_ANTRIAN_JAM = 2
    const val AUTO_RECALL_JAM = 48
    const val PERINGATAN_RECALL_JAM = 24
    const val PERSENTASE_CUPLIKAN = 0.20
    const val MULTIPLIER_ANTRIAN_UNTUK_TAMBAH_STOK = 2
    const val PEMBAGI_STOK_DINAMIS = 3
    // Nama koleksi utama di Firestore.
    const val COLLECTION_USERS = "users"
    const val COLLECTION_BOOKS = "books"
    const val COLLECTION_CATEGORIES = "categories"
    const val COLLECTION_LOANS = "loans"
    const val COLLECTION_QUEUE = "queue"
    const val COLLECTION_FAVORITES = "favorites"
    const val COLLECTION_REVIEWS = "reviews"
    // Nilai status peminjaman dan antrean.
    const val STATUS_AKTIF = "aktif"
    const val STATUS_DIKEMBALIKAN = "dikembalikan"
    const val STATUS_DIPERPANJANG = "diperpanjang"
    const val STATUS_AUTO_RECALL = "auto-recall"
    const val STATUS_BUKU_DIHAPUS = "buku_dihapus"
    const val STATUS_MENUNGGU = "menunggu"
    const val STATUS_TERSEDIA = "tersedia"
    const val STATUS_EXPIRED = "expired"
    // Tipe pinjaman, role akun, dan konversi satuan waktu ke milidetik.
    const val TIPE_PINJAM = "pinjam"
    const val TIPE_KILAT = "kilat"
    const val ROLE_MEMBER = "member"
    const val ROLE_ADMIN = "admin"
    const val MILLIS_PER_HOUR = 3_600_000L
    const val MILLIS_PER_DAY = 86_400_000L

    // Telusuri rantai cause exception hingga 6 tingkat lalu kembalikan pesan bahasa Indonesia yang jelas.
    fun translateError(error: Throwable?, fallback: String = "Terjadi kendala. Coba lagi."): String =
        generateSequence(error) { it.cause }.take(6).firstNotNullOfOrNull(::messageFor) ?: fallback

    // Petakan exception jaringan, Firebase Auth, Firestore, dan Storage ke kalimat error standar (diuji di ErrorMessagesTest).
    private fun messageFor(error: Throwable): String? =
        when (error) {
            is UserMessage -> error.message
            is FirebaseNetworkException, is UnknownHostException, is ConnectException,
            is NoRouteToHostException -> "Periksa koneksi internet, lalu coba lagi."
            is SocketTimeoutException -> "Layanan terlalu lama merespons. Coba lagi."
            is FirebaseTooManyRequestsException -> "Terlalu banyak percobaan. Coba lagi nanti."
            is FirebaseAuthException -> when (error.errorCode) {
                "ERROR_INVALID_EMAIL" -> "Periksa kembali alamat email."
                "ERROR_EMAIL_ALREADY_IN_USE" -> "Email ini sudah terdaftar."
                "ERROR_INVALID_CREDENTIAL", "ERROR_INVALID_LOGIN_CREDENTIALS", "ERROR_WRONG_PASSWORD", "ERROR_USER_NOT_FOUND" ->
                    "Email atau kata sandi salah."
                "ERROR_USER_DISABLED" -> "Akun ini dinonaktifkan."
                "ERROR_WEAK_PASSWORD" -> "Pilih kata sandi yang lebih kuat."
                "ERROR_USER_TOKEN_EXPIRED", "ERROR_REQUIRES_RECENT_LOGIN", "ERROR_INVALID_USER_TOKEN" ->
                    "Silakan masuk kembali."
                else -> null
            }
            is FirebaseFirestoreException -> when (error.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED -> "Anda tidak memiliki akses untuk tindakan ini."
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> "Silakan masuk kembali."
                FirebaseFirestoreException.Code.UNAVAILABLE, FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                    "Layanan sedang sulit dihubungi. Coba lagi."
                else -> null
            }
            is StorageException -> when (error.errorCode) {
                StorageException.ERROR_NOT_AUTHENTICATED -> "Silakan masuk kembali."
                StorageException.ERROR_NOT_AUTHORIZED -> "Akses ke berkas ditolak."
                StorageException.ERROR_RETRY_LIMIT_EXCEEDED -> "Layanan terlalu lama merespons. Coba lagi."
                else -> null
            }
            else -> null
        }
}
