package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.util.UserMessage
import android.content.Context
import android.net.Uri
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.data.model.CatalogBook
import com.example.perpustakaan2.data.model.catalogBook
import com.example.perpustakaan2.data.model.Review
import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.DummyData
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONObject

/**
 * Kelola katalog buku, ulasan dan rating, favorit pengguna, stok dinamis, serta penyalinan berkas lokal.
 * Terhubung ke koleksi Firestore `books`, `categories`, `reviews`, `favorites`, `users`, `loans`, dan `queue`.
 * Dipakai di HomeFragment, SearchFragment, BookshelfFragment, BookDetailActivity, AddEditBookActivity,
 * AdminDashboardActivity, FavoritesActivity, PdfReaderActivity, dan QueueRepository.
 */
class BookRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    private val booksCollection = firestore.collection(Constants.COLLECTION_BOOKS)
    private val categoriesCollection = firestore.collection(Constants.COLLECTION_CATEGORIES)
    private val reviewsCollection = firestore.collection(Constants.COLLECTION_REVIEWS)
    private val favoritesCollection = firestore.collection(Constants.COLLECTION_FAVORITES)
    private val usersCollection = firestore.collection(Constants.COLLECTION_USERS)

    // Gunakan status katalog yang sama di riwayat, rak Plus, dan halaman detail.
    internal fun watchCatalogBook(bookId: String): Flow<CatalogBook> =
        booksCollection.document(bookId).snapshots(MetadataChanges.INCLUDE)
            .map { doc ->
                val book = when {
                    doc.getBoolean("draft") == true -> null
                    doc.exists() -> Book.fromSnapshot(doc)
                    else -> sampleBooks.find { it.id == bookId }
                }
                catalogBook(book, doc.metadata.isFromCache || doc.metadata.hasPendingWrites())
            }
            .distinctUntilChanged()
            .catch { emit(CatalogBook.Unverified) }

    private val sampleBooks get() = if (EpustakaApi.protectedBuild) emptyList() else DummyData.sampleBooks

    // Pantau daftar buku secara realtime; buku contoh hanya untuk build lokal.
    fun getBooksFlow(includeDrafts: Boolean = false): Flow<List<Book>> = callbackFlow {
        val listener = booksCollection.addSnapshotListener { snapshot, error ->
            if (error != null) {
                trySend(sampleBooks)
                return@addSnapshotListener
            }
            val list = snapshot?.documents?.mapNotNull { doc ->
                Book.fromSnapshot(doc).takeIf { includeDrafts || !it.draft }
            } ?: emptyList()

            if (list.isEmpty()) {
                trySend(sampleBooks)
            } else {
                trySend(list.sortedByDescending { it.tanggalUpload })
            }
        }
        awaitClose { listener.remove() }
    }

    // Stok sesi kilat pada dokumen publik hanya berisi slot bebas. Editor memakai kapasitas total.
    suspend fun getBookForEditor(bookId: String): Result<Book> = getBookById(bookId).mapCatching { book ->
        if (!EpustakaApi.protectedBuild) return@mapCatching book
        val stock = EpustakaApi().get("/admin/catalog/stock/$bookId")
        book.copy(stokSesiKilat = stock.getInt("quickCapacity"))
    }

    // Ambil detail satu buku dari Firestore dengan fallback buku contoh khusus build lokal.
    suspend fun getBookById(bookId: String): Result<Book> {
        return try {
            val doc = booksCollection.document(bookId).get().await()
            val book = if (doc.exists()) Book.fromSnapshot(doc)
                else sampleBooks.find { it.id == bookId }
                ?: throw UserMessage("Buku tidak ditemukan")
            Result.success(book)
        } catch (e: Exception) {
            val dummy = sampleBooks.find { it.id == bookId }
            if (dummy != null) Result.success(dummy)
            else Result.failure(e)
        }
    }

    // Masukkan data contoh kategori dan buku ke Firestore sekaligus dalam satu write batch.
    suspend fun seedDummyDataToFirestore(): Result<Unit> {
        return try {
            val batch = firestore.batch()

            for (cat in DummyData.sampleCategories) {
                val catRef = categoriesCollection.document(cat.id)
                batch.set(catRef, cat)
            }

            for (book in DummyData.sampleBooks) {
                val bookRef = booksCollection.document(book.id)
                batch.set(bookRef, book)
            }

            batch.commit().await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Salin berkas pilihan pengguna (sampul atau PDF) dari content URI ke direktori internal aplikasi.
    suspend fun saveOrUploadFile(
        context: Context,
        uri: Uri,
        folder: String,
        extension: String
    ): Result<String> {
        return try {
            val targetDir = File(context.filesDir, folder)
            if (!targetDir.exists()) targetDir.mkdirs()
            val localFile = File(targetDir, "${UUID.randomUUID()}.$extension")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(localFile).use { output ->
                    input.copyTo(output)
                }
            } ?: throw UserMessage("Berkas tidak bisa dibuka. Pilih berkas lain.")
            Result.success("file://${localFile.absolutePath}")
        } catch (localError: Exception) {
            Result.failure(localError)
        }
    }

    // Simpan buku baru ke Firestore dan isi stok tersedia serta waktu unggah default bila kosong.
    suspend fun addBook(book: Book): Result<String> {
        return try {
            val docRef = if (book.id.isNotBlank()) booksCollection.document(book.id) else booksCollection.document()
            val newBook = book.copy(
                id = docRef.id,
                stokTersedia = if (book.stokTersedia > 0) book.stokTersedia else book.stokAwal,
                tanggalUpload = if (book.tanggalUpload > 0) book.tanggalUpload else System.currentTimeMillis()
            )
            docRef.set(newBook).await()
            Result.success(docRef.id)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Server memeriksa versi katalog dan menjaga stok serta statistik terbaru.
    suspend fun saveBook(book: Book, original: Book?): Result<Book> = runCatching {
        if (EpustakaApi.protectedBuild) {
            val request = JSONObject().put("id", book.id)
                .put("judul", book.judul).put("penulis", book.penulis)
                .put("sinopsis", book.sinopsis).put("urlSampul", book.urlSampul)
                .put("kategoriId", book.kategoriId)
                .put("stokAwal", book.stokAwal).put("stokMaksimal", book.stokMaksimal)
                .put("stokSesiKilat", book.stokSesiKilat)
                .put("originalQuick", original?.stokSesiKilat)
                .put("quickIsTotal", true)
                .put("catalogRevision", original?.catalogRevision ?: 0L)
            val saved = EpustakaApi().post("/admin/catalog/book", request)
            book.copy(id = saved.getString("id"), catalogRevision = saved.getLong("catalogRevision"),
                draft = original?.draft ?: true)
        } else if (original == null) {
            book.copy(id = addBook(book).getOrThrow())
        } else {
            val ref = booksCollection.document(book.id)
            firestore.runTransaction { tx ->
                val doc = tx.get(ref)
                if (!doc.exists()) throw UserMessage("Buku sudah tidak tersedia.")
                val latest = Book.fromSnapshot(doc)
                val available = latest.stokTersedia + book.stokAwal - original.stokAwal
                if (available < 0 || latest.stokAwal != original.stokAwal ||
                    (book.stokSesiKilat != original.stokSesiKilat && latest.stokSesiKilat != original.stokSesiKilat)
                ) throw UserMessage("Stok berubah. Buka kembali form.")
                val quick = if (book.stokSesiKilat == original.stokSesiKilat) latest.stokSesiKilat else book.stokSesiKilat
                tx.update(ref, mapOf(
                    "judul" to book.judul, "penulis" to book.penulis, "sinopsis" to book.sinopsis,
                    "urlSampul" to book.urlSampul, "urlPdf" to book.urlPdf, "jumlahHalaman" to book.jumlahHalaman,
                    "kategoriId" to book.kategoriId, "namaKategori" to book.namaKategori, "stokAwal" to book.stokAwal,
                    "stokMaksimal" to book.stokMaksimal, "stokTersedia" to available, "stokSesiKilat" to quick
                ))
                book.copy(stokTersedia = available, stokSesiKilat = quick)
            }.await()
        }
    }

    // Hapus buku lalu hentikan pinjaman aktif dan bersihkan antrean yang terkait.
    suspend fun deleteBook(bookId: String): Result<Unit> {
        return try {
            // 1. Hapus dokumen buku utama
            booksCollection.document(bookId).delete().await()

            // 2. Hentikan semua peminjaman aktif/diperpanjang untuk buku ini
            try {
                val now = System.currentTimeMillis()
                val loanDocs = firestore.collection(Constants.COLLECTION_LOANS)
                    .whereEqualTo("bookId", bookId)
                    .get()
                    .await()
                for (doc in loanDocs.documents) {
                    val status = doc.getString("status") ?: ""
                    if (status == Constants.STATUS_AKTIF || status == Constants.STATUS_DIPERPANJANG) {
                        doc.reference.update(
                            mapOf(
                                "status" to Constants.STATUS_BUKU_DIHAPUS,
                                "tanggalKembali" to now
                            )
                        ).await()
                    }
                }
            } catch (_: Exception) {}

            // 3. Hapus semua antrian untuk buku ini
            try {
                val queueDocs = firestore.collection(Constants.COLLECTION_QUEUE)
                    .whereEqualTo("bookId", bookId)
                    .get()
                    .await()
                for (doc in queueDocs.documents) {
                    doc.reference.delete().await()
                }
            } catch (_: Exception) {}

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Simpan jumlah halaman terbaru hasil pembacaan PDF ke dokumen buku.
    suspend fun updateBookPageCount(bookId: String, totalPages: Int): Result<Unit> {
        return try {
            booksCollection.document(bookId).update("jumlahHalaman", totalPages).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Tambah stok tersedia secara dinamis lewat transaksi jika antrean melewati ambang batas.
    suspend fun recalculateDynamicStock(bookId: String): Result<Unit> {
        return try {
            firestore.runTransaction { transaction ->
                val bookDoc = transaction.get(booksCollection.document(bookId))
                if (!bookDoc.exists()) return@runTransaction
                val book = Book.fromSnapshot(bookDoc)

                val threshold = book.stokAwal * Constants.MULTIPLIER_ANTRIAN_UNTUK_TAMBAH_STOK
                if (book.jumlahAntrian > threshold) {
                    val bonusStok = (book.jumlahAntrian - threshold) / Constants.PEMBAGI_STOK_DINAMIS
                    val newTotal = (book.stokAwal + bonusStok).coerceAtMost(book.stokMaksimal)
                    val activeBorrowers = (book.stokAwal - book.stokTersedia).coerceAtLeast(0)
                    val newAvailable = (newTotal - activeBorrowers).coerceIn(0, book.stokMaksimal)

                    transaction.update(booksCollection.document(bookId), mapOf(
                        "stokTersedia" to newAvailable
                    ))
                }
            }.await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Pantau ulasan buku secara realtime, lalu perkaya nama dan foto profil terbaru dari koleksi users.
    fun getReviewsFlow(bookId: String): Flow<List<Review>> = callbackFlow {
        var enrichJob: Job? = null
        val listener = reviewsCollection.whereEqualTo("bookId", bookId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val rawList = snapshot?.documents?.mapNotNull { doc ->
                    Review.fromSnapshot(doc)
                } ?: emptyList()

                trySend(rawList.sortedByDescending { it.tanggal })

                // Ambil profil terbaru pengulas di background supaya perubahan nama atau foto langsung ikut tampil.
                enrichJob?.cancel()
                enrichJob = launch(Dispatchers.IO) {
                    val userIds = rawList.map { it.userId }.filter { it.isNotBlank() }.distinct()
                    val userProfiles = mutableMapOf<String, Pair<String?, String?>>()
                    for (uId in userIds) {
                        try {
                            val uDoc = usersCollection.document(uId).get().await()
                            if (uDoc.exists()) {
                                userProfiles[uId] = Pair(uDoc.getString("nama"), uDoc.getString("fotoProfil"))
                            }
                        } catch (_: Exception) {}
                    }

                    if (userProfiles.isNotEmpty()) {
                        val updatedList = rawList.map { rev ->
                            val profile = userProfiles[rev.userId]
                            if (profile != null) {
                                rev.copy(
                                    namaUser = profile.first?.ifBlank { rev.namaUser } ?: rev.namaUser,
                                    fotoProfil = profile.second ?: rev.fotoProfil
                                )
                            } else {
                                rev
                            }
                        }
                        trySend(updatedList.sortedByDescending { it.tanggal })
                    }
                }
            }
        awaitClose {
            enrichJob?.cancel()
            listener.remove()
        }
    }

    // Tambah ulasan hanya jika pengguna pernah meminjam buku, memakai Baca Kilat, atau membaca dengan E-Pustaka Plus.
    suspend fun addReview(review: Review): Result<Unit> {
        return try {
            val loanDocs = firestore.collection(Constants.COLLECTION_LOANS)
                .whereEqualTo("userId", review.userId)
                .whereEqualTo("bookId", review.bookId)
                .get()
                .await()

            val hasBorrowed = loanDocs.documents.any { doc ->
                val tipe = doc.getString("tipe") ?: ""
                tipe == Constants.TIPE_PINJAM || tipe == Constants.TIPE_KILAT
            }

            val hasReadWithPlus = if (!hasBorrowed && EpustakaApi.configured) {
                try {
                    EpustakaApi().get("/reader/${review.bookId}/review-eligibility").getBoolean("readWithPlus")
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }

            if (!hasBorrowed && !hasReadWithPlus) {
                return Result.failure(
                    UserMessage("Pinjam buku, gunakan Sesi Kilat, atau baca dengan E-Pustaka Plus sebelum memberi ulasan.")
                )
            }

            val reviewRef = reviewsCollection.document()
            reviewRef.set(review.copy(id = reviewRef.id)).await()
            recalculateBookRating(review.bookId)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Ubah rating dan isi ulasan setelah memastikan pemanggil adalah pemilik ulasan tersebut.
    suspend fun updateReview(reviewId: String, bookId: String, userId: String, newRating: Int, newUlasan: String): Result<Unit> {
        return try {
            val reviewRef = reviewsCollection.document(reviewId)
            val doc = reviewRef.get().await()
            if (!doc.exists()) {
                return Result.failure(UserMessage("Ulasan tidak ditemukan."))
            }
            val authorId = doc.getString("userId") ?: ""
            if (authorId != userId) {
                return Result.failure(UserMessage("Anda hanya bisa mengubah ulasan sendiri."))
            }

            reviewRef.update(mapOf(
                "rating" to newRating,
                "ulasan" to newUlasan,
                "tanggal" to System.currentTimeMillis()
            )).await()

            recalculateBookRating(bookId)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Hapus ulasan milik sendiri lalu hitung ulang rata-rata rating buku.
    suspend fun deleteReview(reviewId: String, bookId: String, userId: String): Result<Unit> {
        return try {
            val reviewRef = reviewsCollection.document(reviewId)
            val doc = reviewRef.get().await()
            if (!doc.exists()) {
                return Result.failure(UserMessage("Ulasan tidak ditemukan."))
            }
            val authorId = doc.getString("userId") ?: ""
            if (authorId != userId) {
                return Result.failure(UserMessage("Anda hanya bisa menghapus ulasan sendiri."))
            }

            reviewRef.delete().await()
            recalculateBookRating(bookId)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Hitung ulang total dan rata-rata rating buku dari seluruh ulasan yang tersimpan.
    private suspend fun recalculateBookRating(bookId: String) {
        try {
            val reviewsSnapshot = reviewsCollection.whereEqualTo("bookId", bookId).get().await()
            val bookRef = booksCollection.document(bookId)
            if (reviewsSnapshot.isEmpty) {
                bookRef.update(mapOf(
                    "jumlahRating" to 0,
                    "rataRating" to 0f
                )).await()
            } else {
                val ratings = reviewsSnapshot.documents.mapNotNull {
                    when (val r = it.get("rating")) {
                        is Number -> r.toFloat()
                        is String -> r.toFloatOrNull()
                        else -> null
                    }
                }
                val count = ratings.size
                val avg = if (count > 0) ratings.average().toFloat() else 0f
                bookRef.update(mapOf(
                    "jumlahRating" to count,
                    "rataRating" to avg
                )).await()
            }
        } catch (_: Exception) {}
    }

    // Tambah atau hapus buku dari favorit pengguna, lalu kembalikan status favorit terbarunya.
    suspend fun toggleFavorite(userId: String, bookId: String): Result<Boolean> {
        return try {
            val query = favoritesCollection
                .whereEqualTo("userId", userId)
                .whereEqualTo("bookId", bookId)
                .get()
                .await()

            if (query.isEmpty) {
                val favDoc = favoritesCollection.document()
                favDoc.set(mapOf(
                    "id" to favDoc.id,
                    "userId" to userId,
                    "bookId" to bookId,
                    "tanggal" to System.currentTimeMillis()
                )).await()
                Result.success(true)
            } else {
                for (doc in query.documents) {
                    doc.reference.delete().await()
                }
                Result.success(false)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Cek sekali apakah buku sedang ada di daftar favorit pengguna.
    suspend fun isBookFavorite(userId: String, bookId: String): Boolean {
        return try {
            val query = favoritesCollection
                .whereEqualTo("userId", userId)
                .whereEqualTo("bookId", bookId)
                .get()
                .await()
            !query.isEmpty
        } catch (e: Exception) {
            false
        }
    }

    // Pantau status favorit satu buku secara realtime untuk tombol bookmark di detail buku.
    fun isFavoriteFlow(userId: String, bookId: String): Flow<Boolean> = callbackFlow {
        val listener = favoritesCollection
            .whereEqualTo("userId", userId)
            .whereEqualTo("bookId", bookId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(false)
                    return@addSnapshotListener
                }
                val isFav = snapshot != null && !snapshot.isEmpty
                trySend(isFav)
            }
        awaitClose { listener.remove() }
    }

    // Pantau daftar ID buku favorit milik pengguna secara realtime.
    fun getUserFavoriteBookIdsFlow(userId: String): Flow<List<String>> = callbackFlow {
        val listener = favoritesCollection.whereEqualTo("userId", userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val ids = snapshot?.documents?.mapNotNull { it.getString("bookId") } ?: emptyList()
                trySend(ids)
            }
        awaitClose { listener.remove() }
    }
}
