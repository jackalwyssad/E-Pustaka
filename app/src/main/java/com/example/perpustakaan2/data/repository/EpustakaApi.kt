package com.example.perpustakaan2.data.repository

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.example.perpustakaan2.BuildConfig
import com.example.perpustakaan2.util.UserMessage
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Klien HTTP ke backend E-Pustaka untuk aksi peminjaman, reader aman, laporan admin, upload PDF, dan Plus QRIS.
 * Terhubung ke endpoint server `BuildConfig.EPUSTAKA_API_URL` dengan token Bearer dari Firebase Auth.
 * Dipakai oleh LoanRepository, QueueRepository, AuthRepository, SecureReaderActivity, PlusActivity,
 * AdminReportsActivity, AdminDashboardActivity, AddEditBookActivity, BookDetailActivity, MainActivity, dan PdfReaderActivity.
 */
internal class EpustakaApi {
    // Cek apakah URL backend HTTPS sudah terpasang dan apakah build wajib lewat jalur server.
    companion object {
        private val endpoint = BuildConfig.EPUSTAKA_API_URL.trimEnd('/')
        val configured: Boolean get() = endpoint.startsWith("https://")
        val protectedBuild: Boolean get() = configured || !BuildConfig.DEBUG
    }

    // Kirim request GET dan parsing responsnya menjadi JSONObject.
    suspend fun get(path: String): JSONObject = JSONObject(
        request(path, null) { it.readBytes().decodeToString() }
    )

    // Kirim request POST berformat JSON ke endpoint backend.
    suspend fun post(path: String, body: JSONObject = JSONObject()): JSONObject = JSONObject(
        request(path, body) { it.readBytes().decodeToString() }
    )

    // Ambil bitmap satu halaman buku dari server secure reader sesuai token akses baca.
    suspend fun page(bookId: String, number: Int, access: String): Bitmap =
        request("/reader/$bookId/page/$number?access=$access", null) { input ->
            BitmapFactory.decodeStream(input) ?: throw UserMessage("Halaman belum bisa ditampilkan. Coba lagi.")
        }

    // Unduh foto bukti pembayaran E-Pustaka Plus untuk diperiksa admin.
    suspend fun paymentProofImage(orderId: String): Bitmap =
        request("/admin/plus/order/$orderId/proof", null) { input ->
            BitmapFactory.decodeStream(input) ?: throw UserMessage("Foto bukti pembayaran gagal ditampilkan.")
        }

    // Unggah foto bukti pembayaran JPEG ke backend dengan catatan opsional di header X-Proof-Note.
    suspend fun uploadPaymentProof(orderId: String, jpegBytes: ByteArray, note: String = ""): JSONObject {
        if (!configured) throw UserMessage("Layanan E-Pustaka belum terhubung.")
        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
        return withContext(Dispatchers.IO) {
            val connection = URL("$endpoint/plus/order/$orderId/proof").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 45_000
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.doOutput = true
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                connection.setRequestProperty("Content-Type", "image/jpeg")
                val trimmedNote = note.trim().take(240)
                if (trimmedNote.isNotEmpty()) {
                    connection.setRequestProperty("X-Proof-Note", URLEncoder.encode(trimmedNote, "UTF-8").replace("+", "%20"))
                }
                connection.setFixedLengthStreamingMode(jpegBytes.size)
                connection.outputStream.use { it.write(jpegBytes) }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val rawError = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    Log.e("EpustakaApi", "uploadPaymentProof($orderId) HTTP $code: $rawError")
                    val message = runCatching { JSONObject(rawError).optString("message") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                    throw ApiError(code, message, "Bukti pembayaran belum bisa dikirim. Coba lagi.")
                }
                JSONObject(connection.inputStream.use { it.readBytes().decodeToString() })
            } finally {
                connection.disconnect()
            }
        }
    }

    // Streaming berkas PDF langsung ke endpoint admin agar upload file besar tetap hemat memori.
    suspend fun uploadPdf(bookId: String, file: File): JSONObject {
        if (!configured) throw UserMessage("Layanan E-Pustaka belum terhubung.")
        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
        return withContext(Dispatchers.IO) {
            val connection = URL("$endpoint/admin/books/$bookId/pdf").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 120_000
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.doOutput = true
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                connection.setRequestProperty("Content-Type", "application/pdf")
                connection.setFixedLengthStreamingMode(file.length())
                file.inputStream().use { input ->
                    connection.outputStream.use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val message = connection.errorStream?.bufferedReader()?.use { reader ->
                        runCatching { JSONObject(reader.readText()).optString("message") }.getOrNull()
                    }
                    throw ApiError(code, message, "PDF belum bisa diterbitkan. Coba lagi.")
                }
                JSONObject(connection.inputStream.use { it.readBytes().decodeToString() })
            } finally {
                connection.disconnect()
            }
        }
    }

    // Jalankan request HTTP inti dengan Firebase ID token dan ubah respons error ke ApiError.
    private suspend fun <T> request(path: String, body: JSONObject?, decode: (java.io.InputStream) -> T): T {
        if (!configured) throw UserMessage("Layanan E-Pustaka belum terhubung.")
        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
        return withContext(Dispatchers.IO) {
            val connection = URL(endpoint + path).openConnection() as HttpURLConnection
            try {
                val detach = path == "/library/device" && body?.optBoolean("enabled") == false
                connection.connectTimeout = if (detach) 1_000 else 10_000
                connection.readTimeout = if (detach) 1_000 else 20_000
                connection.instanceFollowRedirects = false
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
                }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val message = connection.errorStream?.bufferedReader()?.use { reader ->
                        runCatching { JSONObject(reader.readText()).optString("message") }.getOrNull()
                    }
                    throw ApiError(code, message)
                }
                connection.inputStream.use(decode)
            } finally {
                connection.disconnect()
            }
        }
    }
}

// Exception HTTP yang otomatis menerjemahkan kode status atau pesan server ke teks siap tampil.
internal class ApiError(
    val status: Int,
    serverMessage: String?,
    fallback: String = "Layanan belum tersedia. Coba lagi."
) : UserMessage(apiMessage(status, serverMessage, fallback))

// Petakan pesan error dari backend dan kode HTTP ke kalimat bahasa Indonesia yang konsisten di UI.
private fun apiMessage(status: Int, message: String?, fallback: String): String = when (message) {
    "Nama kategori sudah dipakai.", "Kategori sudah tidak tersedia.",
    "Pindahkan buku ke kategori lain sebelum menghapus kategori ini.",
    "Tunggu antrean selesai sebelum mengubah stok.", "Stok masih digunakan peminjam.",
    "Stok sesi kilat berubah. Buka kembali form.", "Data buku berubah. Buka kembali form.",
    "Periksa stok awal, maksimum, dan sesi kilat.", "Lengkapi judul, penulis, dan kategori.",
    "Akun tujuan harus aktif dan emailnya terverifikasi.", "Akses admin sudah berubah.",
    "Tidak dapat mengubah peran sendiri.", "Pengguna tidak ditemukan." -> message
    "Silakan masuk untuk membaca." -> "Silakan masuk untuk membaca."
    "Laporan hanya tersedia untuk admin.", "Harga Plus hanya dapat diubah oleh admin.",
    "Upload PDF hanya tersedia untuk admin." -> "Fitur ini hanya tersedia untuk admin."
    "Buku sudah tidak tersedia.", "Buku tidak ditemukan.", "Data buku tidak ditemukan di katalog." ->
        "Buku ini sudah tidak tersedia."
    "Halaman buku ini sedang disiapkan.", "Halaman belum tersedia." -> "Halaman buku belum tersedia. Coba lagi nanti."
    "Akses baca sudah berakhir atau belum aktif.", "Akses baca sudah berakhir." ->
        "Akses baca belum aktif atau sudah berakhir."
    "Pinjaman tidak ditemukan.", "Antrean tidak ditemukan.", "Buku ini masih memiliki antrean.",
    "Anda sudah terdaftar dalam antrean.", "Giliran Anda belum tersedia.",
    "Hanya pinjaman reguler aktif yang bisa diperpanjang satu kali." -> message
    "Buku ini sudah aktif atau batas pinjaman tercapai." -> "Buku sudah dipinjam atau batas pinjaman tercapai."
    "Stok habis. Silakan masuk antrean." -> "Buku sedang dipinjam. Silakan masuk antrean."
    "Berkas PDF kosong.", "Berkas yang diunggah bukan dokumen PDF yang valid.",
    "Berkas PDF rusak atau tidak dapat dibaca.", "PDF tidak memiliki halaman yang dapat ditampilkan." ->
        "PDF tidak dapat dibaca. Pilih berkas lain."
    "PDF terkunci kata sandi. Gunakan PDF tanpa proteksi sandi." -> "PDF terkunci. Pilih PDF tanpa kata sandi."
    "Tanggal tidak valid.", "Jenis laporan tidak valid.", "Data terlalu banyak. Persempit rentang laporan." -> message
    "Pilih rentang dengan tanggal akhir pada atau setelah tanggal mulai." -> "Tanggal akhir harus pada atau setelah tanggal mulai."
    "Masukkan harga dalam rupiah utuh sesuai rentang yang ditampilkan." -> "Masukkan harga sesuai rentang yang ditampilkan."
    "Harga Plus baru saja berubah. Muat ulang untuk melihat harga terbaru." -> "Harga berubah. Muat ulang untuk melihat harga terbaru."
    "Harga Plus belum tersedia untuk checkout.", "Pembayaran QRIS belum aktif." -> "Pembayaran QRIS belum tersedia."
    "Konfirmasi pembayaran hanya tersedia untuk admin.", "Bukti pembayaran hanya tersedia untuk admin." ->
        "Fitur ini hanya tersedia untuk admin."
    "Foto bukti pembayaran kosong.", "Format foto bukti harus JPEG.", "Ukuran foto bukti maksimal 5 MB.",
    "Pesanan ini sudah lunas.", "Pesanan ini sudah direfund.", "Bukti pembayaran belum diunggah.",
    "Bukti pembayaran tidak ditemukan.", "Pesanan tidak ditemukan." -> message
    else -> when (status) {
        401 -> "Silakan masuk kembali."
        403 -> "Anda tidak memiliki akses untuk tindakan ini."
        404 -> "Data tidak ditemukan."
        405 -> "Fitur ini belum aktif di server. Pastikan pembaruan server sudah selesai di-deploy."
        413 -> "Ukuran berkas melebihi batas yang diizinkan."
        429 -> "Terlalu banyak percobaan. Coba lagi nanti."
        else -> fallback
    }
}

// Helper pemanggilan endpoint /library/action untuk borrow, return, extend, join, cancel, dan claim.
internal suspend fun libraryAction(action: String, field: String, id: String, type: String = "pinjam"): Result<JSONObject> =
    try {
        Result.success(EpustakaApi().post("/library/action", JSONObject().apply {
            put("action", action)
            put(field, id)
            put("tipe", type)
        }))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }
