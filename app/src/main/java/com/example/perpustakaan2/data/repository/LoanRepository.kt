package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.util.UserMessage
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.util.Constants
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Kelola alur peminjaman reguler, Baca Kilat, pengembalian, perpanjangan, progres baca, dan auto-expire.
 * Terhubung ke koleksi Firestore `loans`, `books`, `queue`, `users`, serta `EpustakaApi` pada build protected.
 * Dipakai di BookDetailActivity, BookshelfFragment, MainActivity, PdfReaderActivity, SecureReaderActivity,
 * ReadingHistoryActivity, AdminLoansActivity, AdminDashboardActivity, QueueRepository, dan LibrarySyncService.
 */
class LoanRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    private val loansCollection = firestore.collection(Constants.COLLECTION_LOANS)
    private val booksCollection = firestore.collection(Constants.COLLECTION_BOOKS)
    private val queueCollection = firestore.collection(Constants.COLLECTION_QUEUE)
    private val usersCollection = firestore.collection(Constants.COLLECTION_USERS)

    // Profil hanya memberi sinyal perubahan. Durasi yang berlaku tetap berasal dari API.
    internal fun demoRevisions(uid: String): Flow<String?> = usersCollection.document(uid)
        .snapshots()
        .map { it.get("loanDemoRevision") as? String }
        .retryWhen { _, attempt ->
            if (attempt == 0L) emit(null)
            delay(5_000)
            true
        }

    // Proses pinjam reguler: lewat backend jika protectedBuild, atau cek kuota dan stok langsung di Firestore.
    suspend fun borrowBook(userId: String, book: Book, fromQueue: Boolean = false): Result<String> {
        if (EpustakaApi.protectedBuild) return libraryAction("borrow", "bookId", book.id)
            .mapCatching { it.getString("loanId") }
        return try {
            val effectiveBookId = book.id.ifBlank {
                throw UserMessage("Buku ini belum tersedia.")
            }

            val userLoansSnapshot = loansCollection
                .whereEqualTo("userId", userId)
                .whereEqualTo("status", Constants.STATUS_AKTIF)
                .whereEqualTo("tipe", Constants.TIPE_PINJAM)
                .get()
                .await()

            if (userLoansSnapshot.size() >= Constants.BATAS_PINJAM_AKTIF) {
                throw UserMessage("Batas pinjaman tercapai. Kembalikan satu buku dulu.")
            }

            val alreadyBorrowed = userLoansSnapshot.documents.any { it.getString("bookId") == effectiveBookId }
            if (alreadyBorrowed) {
                throw UserMessage("Anda sedang meminjam buku ini.")
            }

            val bookRef = booksCollection.document(effectiveBookId)
            val bookDoc = bookRef.get().await()
            val currentBook = if (bookDoc.exists()) {
                Book.fromSnapshot(bookDoc)
            } else {
                bookRef.set(book).await()
                book
            }

            if (!fromQueue && currentBook.stokTersedia <= 0) {
                throw UserMessage("Buku sedang dipinjam. Pilih Baca Kilat atau masuk antrean.")
            }

            val loanRef = loansCollection.document()
            val now = System.currentTimeMillis()
            val dueDate = now + (Constants.MASA_PINJAM_HARI * Constants.MILLIS_PER_DAY)

            val loan = Loan(
                id = loanRef.id,
                userId = userId,
                bookId = effectiveBookId,
                judulBuku = currentBook.judul,
                urlSampul = currentBook.urlSampul,
                tipe = Constants.TIPE_PINJAM,
                tanggalPinjam = now,
                tanggalJatuhTempo = dueDate,
                terakhirDibaca = now,
                halamanTerakhir = 1,
                jumlahHalaman = currentBook.jumlahHalaman,
                status = Constants.STATUS_AKTIF,
                urlPdf = currentBook.urlPdf
            )

            loanRef.set(loan).await()

            val bookUpdates = mutableMapOf<String, Any>(
                "jumlahPeminjam" to (currentBook.jumlahPeminjam + 1)
            )
            if (!fromQueue) {
                bookUpdates["stokTersedia"] = (currentBook.stokTersedia - 1).coerceAtLeast(0)
            }
            bookRef.update(bookUpdates).await()

            // Jika pinjam langsung tanpa klaim antrean, hapus entri antrean lama pengguna untuk buku ini.
            if (!fromQueue) {
                try {
                    val queueDocs = queueCollection
                        .whereEqualTo("userId", userId)
                        .whereEqualTo("bookId", effectiveBookId)
                        .get()
                        .await()
                    for (doc in queueDocs.documents) {
                        doc.reference.delete().await()
                    }
                } catch (_: Exception) {}
            }

            Result.success(loanRef.id)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Mulai sesi Baca Kilat berdurasi singkat dan kurangi stokSesiKilat pada dokumen buku.
    suspend fun startQuickSession(userId: String, book: Book): Result<String> {
        if (EpustakaApi.protectedBuild) return libraryAction("borrow", "bookId", book.id, "kilat")
            .mapCatching { it.getString("loanId") }
        return try {
            val effectiveBookId = book.id.ifBlank {
                throw UserMessage("Buku ini belum tersedia.")
            }

            val existing = getActiveLoanForBook(userId, effectiveBookId)
            if (existing != null) {
                throw UserMessage("Anda sudah memiliki sesi peminjaman aktif untuk buku ini.")
            }

            val bookRef = booksCollection.document(effectiveBookId)
            val bookDoc = bookRef.get().await()
            val currentBook = if (bookDoc.exists()) {
                Book.fromSnapshot(bookDoc)
            } else {
                bookRef.set(book).await()
                book
            }

            if (currentBook.stokSesiKilat <= 0) {
                throw UserMessage("Baca Kilat sedang penuh. Coba lagi nanti.")
            }

            val loanRef = loansCollection.document()
            val now = System.currentTimeMillis()
            val dueDate = now + (Constants.MASA_SESI_KILAT_JAM * Constants.MILLIS_PER_HOUR)

            val loan = Loan(
                id = loanRef.id,
                userId = userId,
                bookId = effectiveBookId,
                judulBuku = currentBook.judul,
                urlSampul = currentBook.urlSampul,
                tipe = Constants.TIPE_KILAT,
                tanggalPinjam = now,
                tanggalJatuhTempo = dueDate,
                terakhirDibaca = now,
                halamanTerakhir = 1,
                jumlahHalaman = currentBook.jumlahHalaman,
                status = Constants.STATUS_AKTIF,
                urlPdf = currentBook.urlPdf
            )

            loanRef.set(loan).await()

            val newKilat = (currentBook.stokSesiKilat - 1).coerceAtLeast(0)
            bookRef.update("stokSesiKilat", newKilat).await()

            Result.success(loanRef.id)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Kembalikan buku lewat transaksi supaya status tidak berubah ganda, lalu pulihkan stok dan promosikan antrean.
    suspend fun returnBook(loanId: String): Result<Unit> {
        if (EpustakaApi.protectedBuild) return libraryAction("return", "loanId", loanId).map { Unit }
        return try {
            val loanRef = loansCollection.document(loanId)
            val returnedLoan = firestore.runTransaction { transaction ->
                val loanDoc = transaction.get(loanRef)
                val loan = if (loanDoc.exists()) Loan.fromSnapshot(loanDoc) else null
                    ?: throw UserMessage("Pinjaman tidak ditemukan.")

                if (loan.status != Constants.STATUS_AKTIF && loan.status != Constants.STATUS_DIPERPANJANG) {
                    return@runTransaction null
                }

                transaction.update(
                    loanRef,
                    mapOf(
                        "status" to Constants.STATUS_DIKEMBALIKAN,
                        "tanggalKembali" to System.currentTimeMillis()
                    )
                )
                loan
            }.await() ?: return Result.success(Unit)

            val bookRef = booksCollection.document(returnedLoan.bookId)
            val bookDoc = bookRef.get().await()

            // Pulihkan stok sesuai tipe pinjaman (kilat atau reguler) lalu tawarkan giliran ke pengantre berikutnya.
            if (returnedLoan.tipe == Constants.TIPE_KILAT) {
                var newKilat = 0
                if (bookDoc.exists()) {
                    val currentKilat = bookDoc.getLong("stokSesiKilat")?.toInt() ?: 0
                    val maxKilat = bookDoc.getLong("stokMaksimal")?.toInt() ?: 15
                    newKilat = (currentKilat + 1).coerceAtMost(maxKilat)
                    bookRef.update("stokSesiKilat", newKilat).await()
                }
                promoteNextQueuedUser(bookDoc, bookRef, returnedLoan, Constants.TIPE_KILAT, newKilat)
            } else {
                var newAvailable = 0
                if (bookDoc.exists()) {
                    val currentAvailable = bookDoc.getLong("stokTersedia")?.toInt() ?: 0
                    val maxStock = bookDoc.getLong("stokMaksimal")?.toInt() ?: 15
                    newAvailable = (currentAvailable + 1).coerceAtMost(maxStock)
                    bookRef.update("stokTersedia", newAvailable).await()
                }
                promoteNextQueuedUser(bookDoc, bookRef, returnedLoan, Constants.TIPE_PINJAM, newAvailable)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Auto-borrow: cari pengantre terlama yang lolos cek kuota, buat pinjaman otomatis, lalu kurangi stok.
    private suspend fun promoteNextQueuedUser(
        bookDoc: com.google.firebase.firestore.DocumentSnapshot,
        bookRef: com.google.firebase.firestore.DocumentReference,
        returnedLoan: Loan,
        tipe: String,
        newAvailable: Int
    ) {
        if (newAvailable <= 0 || !bookDoc.exists()) return
        val queueSnap = queueCollection
            .whereEqualTo("bookId", returnedLoan.bookId)
            .whereEqualTo("status", Constants.STATUS_MENUNGGU)
            .get()
            .await()

        val sortedQueue = queueSnap.documents
            .filter { (it.getString("tipe") ?: Constants.TIPE_PINJAM) == tipe }
            .sortedBy { doc ->
                doc.getLong("tanggalAntri")
                    ?: doc.getLong("tanggalDaftar")
                    ?: doc.getLong("nomorUrut")
                    ?: Long.MAX_VALUE
            }

        // Periksa pengantre secara berurutan; lewati yang sudah meminjam buku ini atau kuotanya penuh.
        val currentBook = Book.fromSnapshot(bookDoc)
        for (nextUserDoc in sortedQueue) {
            val queuedUserId = nextUserDoc.getString("userId") ?: continue
            val userActiveLoans = loansCollection
                .whereEqualTo("userId", queuedUserId)
                .whereEqualTo("status", Constants.STATUS_AKTIF)
                .whereEqualTo("tipe", tipe)
                .get()
                .await()

            val alreadyBorrowing = userActiveLoans.documents.any {
                it.getString("bookId") == returnedLoan.bookId
            }
            if (alreadyBorrowing) continue
            if (tipe == Constants.TIPE_PINJAM && userActiveLoans.size() >= Constants.BATAS_PINJAM_AKTIF) {
                continue
            }

            val now = System.currentTimeMillis()
            val dueDate = if (tipe == Constants.TIPE_KILAT) {
                now + (Constants.MASA_SESI_KILAT_JAM * Constants.MILLIS_PER_HOUR)
            } else {
                now + (Constants.MASA_PINJAM_HARI * Constants.MILLIS_PER_DAY)
            }

            val autoLoanRef = loansCollection.document()
            val autoLoan = Loan(
                id = autoLoanRef.id,
                userId = queuedUserId,
                bookId = returnedLoan.bookId,
                judulBuku = currentBook.judul.ifBlank { returnedLoan.judulBuku },
                urlSampul = currentBook.urlSampul.ifBlank { returnedLoan.urlSampul },
                tipe = tipe,
                tanggalPinjam = now,
                tanggalJatuhTempo = dueDate,
                terakhirDibaca = now,
                halamanTerakhir = 1,
                jumlahHalaman = currentBook.jumlahHalaman,
                status = Constants.STATUS_AKTIF,
                urlPdf = currentBook.urlPdf.ifBlank { returnedLoan.urlPdf }
            )
            autoLoanRef.set(autoLoan).await()

            val stockField = if (tipe == Constants.TIPE_KILAT) "stokSesiKilat" else "stokTersedia"
            bookRef.update(
                mapOf(
                    stockField to (newAvailable - 1).coerceAtLeast(0),
                    "jumlahPeminjam" to (currentBook.jumlahPeminjam + 1),
                    "jumlahAntrian" to (currentBook.jumlahAntrian - 1).coerceAtLeast(0)
                )
            ).await()

            nextUserDoc.reference.update(
                mapOf(
                    "status" to "dipinjam",
                    "tanggalDipinjamOtomatis" to now
                )
            ).await()
            break
        }
    }

    // Perpanjang jatuh tempo pinjaman reguler satu kali selama tidak ada pengguna lain di antrean.
    suspend fun extendLoan(loanId: String): Result<Unit> {
        if (EpustakaApi.protectedBuild) return libraryAction("extend", "loanId", loanId).map { Unit }
        return try {
            val loanRef = loansCollection.document(loanId)
            val loanDoc = loanRef.get().await()
            if (!loanDoc.exists()) {
                throw UserMessage("Data peminjaman tidak ditemukan.")
            }

            val loan = Loan.fromSnapshot(loanDoc)
            if (loan.tipe != Constants.TIPE_PINJAM) {
                throw UserMessage("Sesi baca kilat tidak dapat diperpanjang.")
            }
            if (loan.status == Constants.STATUS_DIPERPANJANG) {
                throw UserMessage("Pinjaman ini sudah pernah diperpanjang.")
            }
            if (loan.status != Constants.STATUS_AKTIF) {
                throw UserMessage("Hanya pinjaman aktif yang dapat diperpanjang.")
            }

            val waitingQueue = queueCollection
                .whereEqualTo("bookId", loan.bookId)
                .whereEqualTo("status", Constants.STATUS_MENUNGGU)
                .limit(1)
                .get()
                .await()

            if (!waitingQueue.isEmpty) {
                throw UserMessage("Pinjaman tidak bisa diperpanjang karena buku ini sedang diantre.")
            }

            val newDueDate = loan.tanggalJatuhTempo + (Constants.MASA_PERPANJANG_HARI * Constants.MILLIS_PER_DAY)
            loanRef.update(
                mapOf(
                    "tanggalJatuhTempo" to newDueDate,
                    "status" to Constants.STATUS_DIPERPANJANG
                )
            ).await()

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Simpan halaman terakhir dibaca dan perbarui statistik total halaman serta streak baca harian.
    suspend fun updateReadingProgress(
        loanId: String,
        userId: String,
        page: Int,
        totalBookPages: Int
    ): Result<Unit> {
        return try {
            val now = System.currentTimeMillis()
            val updateMap = mutableMapOf<String, Any>(
                "halamanTerakhir" to page,
                "terakhirDibaca" to now
            )
            if (totalBookPages > 0) {
                updateMap["jumlahHalaman"] = totalBookPages
            }
            loansCollection.document(loanId).update(updateMap).await()

            // Update statistik baca dan hitung streak harian berdasarkan selisih hari sejak terakhir membaca.
            try {
                val userRef = usersCollection.document(userId)
                val userDoc = userRef.get().await()
                if (userDoc.exists()) {
                    val totalHalaman = (userDoc.getLong("totalHalamanDibaca") ?: 0) + 1
                    val lastRead = userDoc.getLong("terakhirBaca") ?: 0L
                    var streak = (userDoc.getLong("streakHari") ?: 0).toInt()

                    val dayInMillis = Constants.MILLIS_PER_DAY
                    val diffDays = (now / dayInMillis) - (lastRead / dayInMillis)

                    if (diffDays == 1L) {
                        streak += 1
                    } else if (diffDays > 1L) {
                        streak = 1
                    } else if (diffDays == 0L && streak == 0) {
                        streak = 1
                    }

                    userRef.update(mapOf(
                        "totalHalamanDibaca" to totalHalaman,
                        "streakHari" to streak,
                        "terakhirBaca" to now
                    )).await()
                }
            } catch (_: Exception) {}

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Server memeriksa tenggat terbaru sehingga snapshot lama tidak bisa membatalkan perpanjangan.
    suspend fun returnIfDue(loanId: String): Result<Unit> =
        if (EpustakaApi.protectedBuild) libraryAction("expire", "loanId", loanId).map { Unit }
        else returnBook(loanId)

    // Cek semua pinjaman aktif yang sudah lewat jatuh tempo lalu kembalikan otomatis.
    suspend fun checkAndAutoExpireLoans(userId: String? = null) {
        try {
            val activeStatuses = listOf(Constants.STATUS_AKTIF, Constants.STATUS_DIPERPANJANG)
            val query = if (!userId.isNullOrBlank()) {
                loansCollection
                    .whereEqualTo("userId", userId)
                    .whereIn("status", activeStatuses)
            } else {
                loansCollection
                    .whereIn("status", activeStatuses)
            }

            val snapshot = query.get().await()
            val now = System.currentTimeMillis()

            for (doc in snapshot.documents) {
                val due = doc.getLong("tanggalJatuhTempo") ?: 0L
                if (due in 1..now) {
                    returnIfDue(doc.id)
                }
            }
        } catch (_: Exception) {}
    }

    // Alias pengecekan kedaluwarsa yang kini ikut mencakup pinjaman reguler maupun sesi kilat.
    suspend fun checkAndAutoExpireKilatLoans(userId: String? = null) {
        checkAndAutoExpireLoans(userId)
    }

    // Pantau pinjaman aktif pengguna secara realtime sambil otomatis mengembalikan yang sudah lewat tenggat.
    fun getActiveLoansFlow(userId: String): Flow<List<Loan>> = callbackFlow {
        val listener = loansCollection
            .whereEqualTo("userId", userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val now = System.currentTimeMillis()
                val list = snapshot?.documents?.mapNotNull { doc ->
                    Loan.fromSnapshot(doc)
                } ?: emptyList()

                // Deteksi pinjaman (kilat maupun reguler 7 hari/diperpanjang) yang sudah lewat jatuh tempo
                val (expiredLoans, activeList) = list.partition {
                    (it.status == Constants.STATUS_AKTIF || it.status == Constants.STATUS_DIPERPANJANG) &&
                        it.tanggalJatuhTempo in 1..now
                }

                if (expiredLoans.isNotEmpty()) {
                    launch(Dispatchers.IO) {
                        for (exp in expiredLoans) {
                            try { returnIfDue(exp.id) } catch (_: Exception) {}
                        }
                    }
                }

                val active = activeList.filter { it.status == Constants.STATUS_AKTIF || it.status == Constants.STATUS_DIPERPANJANG }
                    .sortedByDescending { it.tanggalPinjam }
                trySend(active)
            }
        awaitClose { listener.remove() }
    }

    // Pantau semua pinjaman aktif seluruh pengguna (untuk layar admin), urut dari jatuh tempo paling dekat.
    fun getAllActiveLoansFlow(): Flow<List<Loan>> = callbackFlow {
        val listener = loansCollection
            .whereIn("status", listOf(Constants.STATUS_AKTIF, Constants.STATUS_DIPERPANJANG))
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { doc ->
                    Loan.fromSnapshot(doc)
                } ?: emptyList()
                trySend(list.sortedBy { it.tanggalJatuhTempo })
            }
        awaitClose { listener.remove() }
    }

    // Pantau seluruh riwayat pinjaman pengguna diurutkan dari yang terbaru.
    fun getLoanHistoryFlow(userId: String): Flow<List<Loan>> = callbackFlow {
        val listener = loansCollection
            .whereEqualTo("userId", userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { doc ->
                    Loan.fromSnapshot(doc)
                } ?: emptyList()
                trySend(list.sortedByDescending { it.tanggalPinjam })
            }
        awaitClose { listener.remove() }
    }

    // Cari pinjaman aktif pengguna untuk satu buku; jika sudah jatuh tempo langsung kembalikan dan balas null.
    suspend fun getActiveLoanForBook(userId: String, bookId: String): Loan? {
        return try {
            val docs = loansCollection
                .whereEqualTo("userId", userId)
                .whereEqualTo("bookId", bookId)
                .get()
                .await()
            val active = docs.documents.mapNotNull { Loan.fromSnapshot(it) }
                .firstOrNull { it.status == Constants.STATUS_AKTIF || it.status == Constants.STATUS_DIPERPANJANG }

            if (active != null && active.tanggalJatuhTempo in 1..System.currentTimeMillis()) {
                returnIfDue(active.id)
                null
            } else {
                active
            }
        } catch (e: Exception) {
            null
        }
    }
}
