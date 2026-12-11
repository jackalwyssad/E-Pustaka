package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.UserMessage
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

/**
 * Susun laporan ringkas aktivitas peminjaman dan antrean langsung dari Firestore saat backend tidak dipakai.
 * Terhubung ke AuthRepository serta koleksi Firestore `loans` dan `queue`.
 * Dipakai oleh AdminReportsActivity sebagai fallback lokal laporan admin.
 */
internal suspend fun localLibraryReport(from: Long, until: Long): JSONObject = coroutineScope {
    // Pastikan hanya akun admin aktif yang bisa menarik data laporan.
    val auth = AuthRepository()
    val user = auth.currentUser ?: throw UserMessage("Masuk sebagai admin untuk melihat laporan.")
    if (auth.getUserProfile(user.uid).getOrThrow().role != Constants.ROLE_ADMIN) {
        throw UserMessage("Laporan hanya tersedia untuk admin.")
    }
    val db = FirebaseFirestore.getInstance()
    val loans = db.collection(Constants.COLLECTION_LOANS)
    // Jalankan query peminjaman, pengembalian, pinjaman aktif, dan antrean secara paralel dari server.
    val started = async { loans.whereGreaterThanOrEqualTo("tanggalPinjam", from)
        .whereLessThan("tanggalPinjam", until).limit(5_001).get(Source.SERVER).await() }
    val returned = async { loans.whereGreaterThanOrEqualTo("tanggalKembali", from)
        .whereLessThan("tanggalKembali", until).count().get(com.google.firebase.firestore.AggregateSource.SERVER).await().count }
    val open = async { loans.whereIn("status", listOf("aktif", "diperpanjang")).get(Source.SERVER).await() }
    val waiting = async { db.collection(Constants.COLLECTION_QUEUE).whereEqualTo("status", Constants.STATUS_MENUNGGU)
        .count().get(com.google.firebase.firestore.AggregateSource.SERVER).await().count }
    val records = started.await().documents
    // Batasi maksimal 5.000 baris agar memori dan waktu agregasi di perangkat tetap aman.
    if (records.size > 5_000) throw UserMessage("Data terlalu banyak. Persempit rentang laporan.")
    val fast = records.count { it.getString("tipe") == Constants.TIPE_KILAT }
    val now = System.currentTimeMillis()
    val deadlines = open.await().documents.mapNotNull { it.getLong("tanggalJatuhTempo")?.takeIf { date -> date > 0 } }
    val metrics = listOf(
        "Pinjaman reguler" to (records.size - fast), "Sesi Kilat" to fast, "Pengembalian" to returned.await(),
        "Pinjaman aktif saat ini" to deadlines.count { it > now },
        "Terlambat saat ini" to deadlines.count { it <= now }, "Antrean menunggu saat ini" to waiting.await()
    )
    // Kelompokkan jumlah peminjaman per judul buku lalu urutkan dari yang paling sering dipinjam.
    val titles = records.groupingBy { it.getString("judulBuku").orEmpty().ifBlank { it.getString("bookId").orEmpty() } }
        .eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
    JSONObject()
        .put("metrics", JSONArray(metrics.map { (label, value) -> JSONObject().put("label", label).put("value", value) }))
        .put("columns", JSONArray(listOf("Buku", "Aktivitas", "Jumlah")))
        .put("rows", JSONArray(titles.map { JSONArray(listOf(it.key, "Peminjaman", it.value.toString())) }))
}
