package com.example.perpustakaan2.ui

import com.example.perpustakaan2.data.model.extensionText
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import com.example.perpustakaan2.R
import com.example.perpustakaan2.adapter.ReviewAdapter
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.example.perpustakaan2.data.model.Review
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.BookRepository
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.data.repository.LoanDurations
import com.example.perpustakaan2.data.repository.observeDurations
import com.example.perpustakaan2.data.repository.QueueRepository
import com.example.perpustakaan2.databinding.ActivityBookDetailBinding
import com.example.perpustakaan2.databinding.DialogReviewBinding
import com.example.perpustakaan2.util.Constants
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale

// Halaman detail buku: tampilkan info, stok, pinjam reguler/kilat, antrean, favorit, dan ulasan pembaca.
// Memakai layout activity_book_detail.xml dan dialog_review.xml; terhubung ke AuthRepository, BookRepository,
// LoanRepository, QueueRepository, Firestore (pantau hapus buku real-time), serta EpustakaApi (/plus).
// Membuka PdfReaderActivity untuk baca/preview dan SecureReaderActivity untuk akses baca E-Pustaka Plus.
class BookDetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
    }

    private lateinit var binding: ActivityBookDetailBinding

    private val authRepository = AuthRepository()
    private val bookRepository = BookRepository()
    private val loanRepository = LoanRepository()
    private val queueRepository = QueueRepository()

    private var bookId: String = ""
    private var currentBook: Book? = null
    private var durations = LoanDurations()
    private var activeLoan: Loan? = null
    private var activeQueue: QueueEntry? = null
    private var isFavorite: Boolean = false
    private var hasBorrowedBook: Boolean = false
    private var hasReadWithPlus: Boolean = false
    private var canWriteReview: Boolean = false
    private var isAutoReturningKilat: Boolean = false
    private var bookDeletedListener: ListenerRegistration? = null

    private lateinit var reviewAdapter: ReviewAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBookDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        bookId = intent.getStringExtra(EXTRA_BOOK_ID) ?: ""
        if (bookId.isEmpty()) {
            Toast.makeText(this, "Buku tidak ditemukan", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setupToolbar()
        setupReviewsRecyclerView()
        setupButtons()
        observeData()
    }

    // Atur tombol kembali dan aksi tambah atau hapus buku dari daftar favorit.
    private fun setupToolbar() {
        binding.toolbarDetail.setNavigationOnClickListener { finish() }

        binding.btnFavorite.setOnClickListener {
            val uid = authRepository.currentUser?.uid
            if (uid == null) {
                Toast.makeText(this, "Silakan login untuk menyimpan favorit", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                bookRepository.toggleFavorite(uid, bookId)
            }
        }
    }

    // Siapkan daftar ulasan pembaca lengkap dengan opsi edit dan hapus untuk ulasan milik sendiri.
    private fun setupReviewsRecyclerView() {
        val currentUid = authRepository.currentUser?.uid ?: ""
        reviewAdapter = ReviewAdapter(
            currentUserId = currentUid,
            onEditClick = { review -> showReviewDialog(review) },
            onDeleteClick = { review -> showDeleteReviewDialog(review) }
        )
        binding.rvReviews.apply {
            layoutManager = LinearLayoutManager(this@BookDetailActivity)
            adapter = reviewAdapter
            isNestedScrollingEnabled = false
        }
    }

    // Pasang aksi baca Plus, lanjut baca, perpanjang, kembalikan, preview, pinjam/antre reguler & kilat, dan ulasan.
    private fun setupButtons() {
        binding.btnPlusRead.setOnClickListener {
            startActivity(SecureReaderActivity.open(this, bookId, "plus"))
        }
        binding.btnContinueReading.setOnClickListener {
            val loan = activeLoan ?: return@setOnClickListener
            val pdfTarget = if (!currentBook?.urlPdf.isNullOrBlank()) currentBook!!.urlPdf else loan.urlPdf
            openPdfReader(
                pdfUrl = pdfTarget,
                isPreview = false,
                loanId = loan.id,
                startPage = loan.halamanTerakhir,
                isKilat = loan.tipe == Constants.TIPE_KILAT,
                dueDate = loan.tanggalJatuhTempo
            )
        }

        binding.btnExtendLoanDetail.setOnClickListener {
            val loan = activeLoan ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("Perpanjang Pinjaman")
                .setMessage("Perpanjang masa pinjam buku \"${loan.judulBuku}\" selama ${loan.extensionText}? (Hanya dapat dilakukan 1 kali jika tidak ada antrian)")
                .setPositiveButton("Perpanjang (+${loan.extensionText})") { _, _ ->
                    binding.btnExtendLoanDetail.isEnabled = false
                    lifecycleScope.launch {
                        try {
                            val res = loanRepository.extendLoan(loan.id)
                            res.fold(
                                onSuccess = {
                                    Toast.makeText(
                                        this@BookDetailActivity,
                                        "Masa pinjam berhasil diperpanjang ${loan.extensionText}!",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refreshBook()
                                },
                                onFailure = { e ->
                                    Toast.makeText(
                                        this@BookDetailActivity,
                                        Constants.translateError(e, "Favorit gagal diperbarui. Coba lagi."),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                        } finally {
                            binding.btnExtendLoanDetail.isEnabled = true
                        }
                    }
                }
                .setNegativeButton("Batal", null)
                .show()
        }

        binding.btnReturnBookDetail.setOnClickListener {
            val loan = activeLoan ?: return@setOnClickListener
            val isKilat = loan.tipe == Constants.TIPE_KILAT
            val title = if (isKilat) "Akhiri Sesi Kilat" else "Kembalikan Buku"
            val message = if (isKilat) {
                "Apakah Anda ingin mengakhiri Sesi Baca Kilat untuk buku \"${loan.judulBuku}\" sekarang? Slot kilat akan dikembalikan."
            } else {
                "Apakah Anda yakin ingin mengembalikan buku \"${loan.judulBuku}\"?"
            }

            AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(if (isKilat) "Akhiri Sesi" else "Kembalikan") { _, _ ->
                    lifecycleScope.launch {
                        val res = loanRepository.returnBook(loan.id)
                        res.fold(
                            onSuccess = {
                                Toast.makeText(
                                    this@BookDetailActivity,
                                    if (isKilat) "Sesi kilat telah diakhiri." else "Buku berhasil dikembalikan.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                activeLoan = null
                                refreshBook()
                                updateLoanAndQueueUI()
                            },
                            onFailure = { e ->
                                Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Buku gagal dikembalikan. Coba lagi."), Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }
                .setNegativeButton("Batal", null)
                .show()
        }

        binding.btnReadPreview.setOnClickListener {
            val book = currentBook ?: return@setOnClickListener
            openPdfReader(book.urlPdf, isPreview = true, maxPreviewPercent = 20, startPage = 1)
        }

        binding.btnQuickSession.setOnClickListener {
            val uid = authRepository.currentUser?.uid
            if (uid == null) {
                Toast.makeText(this, "Silakan login untuk meminjam buku kilat", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val book = currentBook ?: return@setOnClickListener
            binding.btnQuickSession.isEnabled = false
            lifecycleScope.launch {
                try {
                    if (book.stokSesiKilat > 0) {
                        val res = loanRepository.startQuickSession(uid, book)
                        res.fold(
                            onSuccess = {
                                Toast.makeText(this@BookDetailActivity, "Sesi baca kilat dimulai.", Toast.LENGTH_SHORT).show()
                                refreshBook()
                            },
                            onFailure = { e ->
                                Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Sesi Baca Kilat gagal dimulai. Coba lagi."), Toast.LENGTH_LONG).show()
                            }
                        )
                    } else {
                        val res = queueRepository.joinQueue(uid, book, Constants.TIPE_KILAT)
                        res.fold(
                            onSuccess = { queuePos ->
                                activeQueue = QueueEntry(
                                    userId = uid,
                                    bookId = book.id,
                                    judulBuku = book.judul,
                                    urlSampul = book.urlSampul,
                                    nomorUrut = queuePos,
                                    status = Constants.STATUS_MENUNGGU,
                                    tipe = Constants.TIPE_KILAT
                                )
                                updateLoanAndQueueUI()
                                Toast.makeText(this@BookDetailActivity, "Anda telah masuk antrian Sesi Kilat (#$queuePos)", Toast.LENGTH_SHORT).show()
                                refreshBook()
                            },
                            onFailure = { e ->
                                Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Gagal masuk antrean Baca Kilat. Coba lagi."), Toast.LENGTH_LONG).show()
                            }
                        )
                    }
                } finally {
                    binding.btnQuickSession.isEnabled = true
                }
            }
        }

        binding.btnBorrowBook.setOnClickListener {
            val uid = authRepository.currentUser?.uid
            if (uid == null) {
                Toast.makeText(this, "Silakan login untuk meminjam buku", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val book = currentBook ?: return@setOnClickListener

            binding.btnBorrowBook.isEnabled = false
            if (book.stokTersedia > 0) {
                lifecycleScope.launch {
                    try {
                        val res = loanRepository.borrowBook(uid, book)
                        res.fold(
                            onSuccess = {
                                Toast.makeText(this@BookDetailActivity, "Buku berhasil dipinjam.", Toast.LENGTH_SHORT).show()
                                refreshBook()
                            },
                            onFailure = { e ->
                                Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Buku gagal dipinjam. Coba lagi."), Toast.LENGTH_LONG).show()
                            }
                        )
                    } finally {
                        binding.btnBorrowBook.isEnabled = true
                    }
                }
            } else {
                lifecycleScope.launch {
                    try {
                        val res = queueRepository.joinQueue(uid, book)
                        res.fold(
                            onSuccess = { queuePos ->
                                activeQueue = QueueEntry(
                                    userId = uid,
                                    bookId = book.id,
                                    judulBuku = book.judul,
                                    urlSampul = book.urlSampul,
                                    nomorUrut = queuePos,
                                    status = Constants.STATUS_MENUNGGU
                                )
                                updateLoanAndQueueUI()
                                Toast.makeText(this@BookDetailActivity, "Anda telah masuk dalam antrian peminjaman (#$queuePos)", Toast.LENGTH_SHORT).show()
                                refreshBook()
                            },
                            onFailure = { e ->
                                Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Gagal masuk antrean peminjaman. Coba lagi."), Toast.LENGTH_LONG).show()
                            }
                        )
                    } finally {
                        binding.btnBorrowBook.isEnabled = true
                    }
                }
            }
        }

        binding.btnCancelQueueFromDetail.setOnClickListener {
            val queue = activeQueue ?: return@setOnClickListener
            binding.btnCancelQueueFromDetail.isEnabled = false
            lifecycleScope.launch {
                try {
                    val res = queueRepository.cancelQueue(queue.id, queue.bookId)
                    res.fold(
                        onSuccess = {
                            activeQueue = null
                            updateLoanAndQueueUI()
                            Toast.makeText(this@BookDetailActivity, "Antrian berhasil dibatalkan", Toast.LENGTH_SHORT).show()
                            refreshBook()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Antrean gagal dibatalkan. Coba lagi."), Toast.LENGTH_SHORT).show()
                        }
                    )
                } finally {
                    binding.btnCancelQueueFromDetail.isEnabled = true
                }
            }
        }

        binding.btnAddReview.setOnClickListener {
            val uid = authRepository.currentUser?.uid
            if (uid == null) {
                Toast.makeText(this, "Silakan login untuk menulis ulasan", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!canWriteReview) {
                Toast.makeText(this, "Anda hanya dapat memberi ulasan setelah meminjam buku, menggunakan Sesi Kilat, atau membaca dengan E-Pustaka Plus.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            showReviewDialog(null)
        }
    }

    // Muat ulang data buku dari repository dan tutup halaman kalau buku sudah dihapus admin.
    private fun refreshBook() {
        lifecycleScope.launch {
            val res = bookRepository.getBookById(bookId)
            if (res.isSuccess && res.getOrNull() == null) {
                Toast.makeText(this@BookDetailActivity, "Buku ini telah dihapus oleh Admin.", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            res.getOrNull()?.let {
                currentBook = it
                bindBook(it)
            }
        }
    }

    // Pantau perubahan buku, ulasan, pinjaman aktif, riwayat (syarat ulasan), antrean, dan status favorit.
    private fun observeData() {
        val currentUid = authRepository.currentUser?.uid

        refreshBook()

        // Pantau penghapusan buku secara real-time agar halaman detail ikut tertutup
        // (termasuk saat pengguna sedang membaca di PdfReaderActivity di atasnya)
        var bookExistedInFirestore = false
        bookDeletedListener = FirebaseFirestore.getInstance()
            .collection(Constants.COLLECTION_BOOKS)
            .document(bookId)
            .addSnapshotListener { snapshot, error ->
                if (error == null && snapshot != null) {
                    if (snapshot.exists()) {
                        bookExistedInFirestore = true
                        val updatedBook = Book.fromSnapshot(snapshot)
                        currentBook = updatedBook
                        bindBook(updatedBook)
                    } else if (bookExistedInFirestore) {
                        if (!isFinishing && !isDestroyed) {
                            finish()
                        }
                    }
                }
            }

        lifecycleScope.launch {
            bookRepository.getReviewsFlow(bookId).collectLatest { reviews ->
                reviewAdapter.submitList(reviews)
                binding.tvEmptyReviews.visibility = if (reviews.isEmpty()) View.VISIBLE else View.GONE
                binding.tvReviewSectionTitle.text = "Ulasan Pembaca (${reviews.size})"
            }
        }

        if (currentUid != null) {
            if (EpustakaApi.configured) lifecycleScope.launch {
                val api = EpustakaApi()
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    observeDurations(loanRepository.demoRevisions(currentUid), load = {
                        val settings = api.get("/library/durations")
                        if (settings.getBoolean("demo")) {
                            LoanDurations.demo(settings.getInt("regularSeconds"), settings.getInt("quickSeconds"))
                        } else LoanDurations.normal
                    }) { updated ->
                        durations = updated
                        updateLoanAndQueueUI()
                    }
                }
            }
            lifecycleScope.launch {
                loanRepository.getActiveLoansFlow(currentUid).collectLatest { loans ->
                    activeLoan = loans.find { it.bookId == bookId }
                    updateLoanAndQueueUI()
                }
            }

            lifecycleScope.launch {
                loanRepository.getLoanHistoryFlow(currentUid).collectLatest { allLoans ->
                    hasBorrowedBook = allLoans.any {
                        it.bookId == bookId && (it.tipe == Constants.TIPE_PINJAM || it.tipe == Constants.TIPE_KILAT)
                    }
                    updateReviewEligibility()
                }
            }

            lifecycleScope.launch {
                queueRepository.getUserQueuesFlow(currentUid).collectLatest { queues ->
                    activeQueue = queues.find { it.bookId == bookId }
                    updateLoanAndQueueUI()
                }
            }

            lifecycleScope.launch {
                bookRepository.isFavoriteFlow(currentUid, bookId).collectLatest { fav ->
                    isFavorite = fav
                    binding.btnFavorite.setImageResource(
                        if (isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border
                    )
                    binding.btnFavorite.imageTintList = getColorStateList(
                        if (isFavorite) R.color.error else R.color.text_primary
                    )
                }
            }
        }
    }

    // Isi tampilan detail buku: judul, rating, metrik, progres stok, sinopsis, dan sampul.
    private fun bindBook(book: Book) {
        binding.tvDetailTitle.text = book.judul
        binding.tvDetailAuthor.text = book.penulis
        binding.tvDetailCategory.text = book.namaKategori
        binding.tvDetailRating.text = if (book.rataRating > 0f) {
            "★ ${String.format(Locale.US, "%.1f", book.rataRating)}"
        } else {
            "★ -"
        }
        binding.tvDetailRatingCount.text = "(${book.jumlahRating} Ulasan)"

        binding.tvMetricPages.text = "${book.jumlahHalaman}\nHalaman"
        binding.tvMetricBorrowers.text = "${book.jumlahPeminjam}\nPeminjam"
        binding.tvMetricStock.text = "${book.stokTersedia}/${book.stokMaksimal}\nTersedia"
        binding.tvMetricKilat.text = "${book.stokSesiKilat}\nSlot Kilat"

        binding.tvStockDetailStatus.text = "Ketersediaan Stok Fisik / Lisensi (${book.stokTersedia} dari ${book.stokMaksimal} tersedia)"
        val progress = if (book.stokMaksimal > 0) (book.stokTersedia * 100 / book.stokMaksimal) else 0
        binding.pbStock.progress = progress

        binding.tvDetailSynopsis.text = book.sinopsis.ifBlank { "Tidak ada sinopsis." }

        if (book.urlSampul.isNotBlank()) {
            binding.ivDetailCover.load(book.urlSampul) {
                crossfade(true)
                placeholder(R.drawable.ic_book)
                error(R.drawable.ic_book)
            }
        } else {
            binding.ivDetailCover.setImageResource(R.drawable.ic_book)
        }

        updateLoanAndQueueUI()
    }

    // Sesuaikan tombol aksi sesuai kondisi: pinjaman aktif (termasuk auto-kembali lewat tempo), antrean, atau stok.
    private fun updateLoanAndQueueUI() {
        val book = currentBook ?: return

        if (activeLoan != null) {
            val loan = activeLoan!!
            val now = System.currentTimeMillis()

            // Jika pinjaman (kilat maupun reguler/diperpanjang) telah melewati jatuh tempo, otomatis kembalikan
            if ((loan.status == Constants.STATUS_AKTIF || loan.status == Constants.STATUS_DIPERPANJANG) &&
                loan.tanggalJatuhTempo in 1..now
            ) {
                if (!isAutoReturningKilat) {
                    isAutoReturningKilat = true
                    lifecycleScope.launch {
                        try {
                            loanRepository.returnIfDue(loan.id)
                            activeLoan = null
                            refreshBook()
                        } finally {
                            isAutoReturningKilat = false
                        }
                    }
                }
                return
            }

            binding.btnContinueReading.visibility = View.VISIBLE
            binding.btnReturnBookDetail.visibility = View.VISIBLE
            binding.btnExtendLoanDetail.text = "Perpanjang (+${loan.extensionText})"
            binding.btnExtendLoanDetail.visibility = if (
                loan.tipe == Constants.TIPE_PINJAM && loan.status == Constants.STATUS_AKTIF
            ) {
                View.VISIBLE
            } else {
                View.GONE
            }

            if (loan.tipe == Constants.TIPE_KILAT) {
                binding.btnContinueReading.text = "Lanjut Baca Kilat"
                binding.btnReturnBookDetail.text = "Akhiri Sesi Kilat Sekarang"
            } else {
                binding.btnContinueReading.text = "Lanjut Membaca (Hal ${loan.halamanTerakhir})"
                binding.btnReturnBookDetail.text = "Kembalikan Buku"
            }

            binding.cardQueueActive.visibility = View.GONE
            binding.btnBorrowBook.visibility = View.GONE
            binding.btnQuickSession.visibility = View.GONE
            binding.tvQueueNotice.visibility = View.GONE
            binding.tvKilatNotice.visibility = View.GONE
            return
        }

        binding.btnReturnBookDetail.visibility = View.GONE
        binding.btnExtendLoanDetail.visibility = View.GONE
        binding.btnContinueReading.visibility = View.GONE

        if (activeQueue != null) {
            binding.cardQueueActive.visibility = View.VISIBLE
            val isKilatQueue = activeQueue?.tipe == Constants.TIPE_KILAT
            val queueLabel = if (isKilatQueue) "Antrian Sesi Kilat" else "Antrian Reguler"
            binding.tvUserQueuePosition.text = if (activeQueue?.status == Constants.STATUS_TERSEDIA) {
                "Giliran Anda telah tiba! Segera klaim buku di menu Rak Buku -> Antrian."
            } else {
                "$queueLabel — Nomor Urut Anda: #${activeQueue?.nomorUrut}"
            }
            binding.btnBorrowBook.visibility = View.GONE
            binding.btnQuickSession.visibility = View.GONE
            binding.tvQueueNotice.visibility = View.GONE
            binding.tvKilatNotice.visibility = View.GONE
            return
        }

        binding.cardQueueActive.visibility = View.GONE
        binding.btnBorrowBook.visibility = View.VISIBLE
        binding.btnQuickSession.visibility = View.VISIBLE

        if (book.stokTersedia > 0) {
            binding.btnBorrowBook.text = "Pinjam Buku${durations.regularLabel}"
            binding.btnBorrowBook.setBackgroundColor(getColor(R.color.primary))
            binding.tvQueueNotice.visibility = View.GONE
        } else {
            binding.btnBorrowBook.text = "Masuk Antrian Buku"
            binding.btnBorrowBook.setBackgroundColor(getColor(R.color.secondary))
            binding.tvQueueNotice.visibility = View.VISIBLE
            binding.tvQueueNotice.text = "Buku sedang dipinjam seluruhnya. Masuk antrian agar otomatis dipinjam saat dikembalikan!"
        }

        if (book.stokSesiKilat > 0) {
            binding.btnQuickSession.visibility = View.VISIBLE
            binding.btnQuickSession.text = "Baca Kilat${durations.quickLabel}"
            binding.tvKilatNotice.visibility = View.GONE
        } else {
            binding.btnQuickSession.visibility = View.VISIBLE
            binding.btnQuickSession.text = "Masuk Antrian Sesi Kilat"
            binding.tvKilatNotice.visibility = View.VISIBLE
            binding.tvKilatNotice.text = "Slot baca kilat sedang penuh. Masuk antrian agar otomatis dimulai saat slot kosong!"
        }
    }

    // Buka PdfReaderActivity dengan parameter buku, mode preview, atau detail pinjaman aktif.
    private fun openPdfReader(
        pdfUrl: String,
        isPreview: Boolean,
        maxPreviewPercent: Int = 100,
        loanId: String = "",
        startPage: Int = 1,
        isKilat: Boolean = false,
        dueDate: Long = 0L
    ) {
        val intent = Intent(this, PdfReaderActivity::class.java).apply {
            putExtra(PdfReaderActivity.EXTRA_BOOK_ID, bookId)
            putExtra(PdfReaderActivity.EXTRA_BOOK_TITLE, currentBook?.judul ?: "Buku")
            putExtra(PdfReaderActivity.EXTRA_PDF_URL, pdfUrl)
            putExtra(PdfReaderActivity.EXTRA_IS_PREVIEW, isPreview)
            putExtra(PdfReaderActivity.EXTRA_MAX_PREVIEW_PERCENT, maxPreviewPercent)
            putExtra(PdfReaderActivity.EXTRA_LOAN_ID, loanId)
            putExtra(PdfReaderActivity.EXTRA_START_PAGE, startPage)
            putExtra(PdfReaderActivity.EXTRA_IS_KILAT, isKilat)
            putExtra(PdfReaderActivity.EXTRA_DUE_DATE, dueDate)
        }
        startActivity(intent)
    }

    // Tampilkan dialog tambah atau edit ulasan beserta rating bintang 1 sampai 5.
    private fun showReviewDialog(existingReview: Review?) {
        val dialogBinding = DialogReviewBinding.inflate(LayoutInflater.from(this))
        val isEdit = existingReview != null

        if (isEdit) {
            dialogBinding.tvDialogReviewTitle.text = "Edit Ulasan Anda"
            dialogBinding.rbReviewRating.rating = existingReview!!.rating.toFloat()
            dialogBinding.etReviewText.setText(existingReview.ulasan)
        }

        AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setPositiveButton(if (isEdit) "Perbarui" else "Kirim Ulasan") { _, _ ->
                val rating = dialogBinding.rbReviewRating.rating.toInt().coerceIn(1, 5)
                val comment = dialogBinding.etReviewText.text.toString().trim()
                if (comment.isEmpty()) {
                    Toast.makeText(this, "Harap tulis ulasan Anda", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val currentUid = authRepository.currentUser?.uid ?: return@setPositiveButton

                lifecycleScope.launch {
                    val res = if (isEdit) {
                        bookRepository.updateReview(
                            reviewId = existingReview!!.id,
                            bookId = bookId,
                            userId = currentUid,
                            newRating = rating,
                            newUlasan = comment
                        )
                    } else {
                        val user = authRepository.getUserProfile(currentUid).getOrNull()
                        val review = Review(
                            userId = currentUid,
                            bookId = bookId,
                            namaUser = user?.nama ?: "Anggota",
                            fotoProfil = user?.fotoProfil,
                            rating = rating,
                            ulasan = comment
                        )
                        bookRepository.addReview(review)
                    }

                    res.fold(
                        onSuccess = {
                            Toast.makeText(this@BookDetailActivity, if (isEdit) "Ulasan diperbarui" else "Ulasan berhasil dikirim", Toast.LENGTH_SHORT).show()
                            refreshBook()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Ulasan gagal disimpan. Coba lagi."), Toast.LENGTH_LONG).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Konfirmasi sebelum menghapus ulasan milik pengguna.
    private fun showDeleteReviewDialog(review: Review) {
        val currentUid = authRepository.currentUser?.uid ?: return
        AlertDialog.Builder(this)
            .setTitle("Hapus Ulasan")
            .setMessage("Apakah Anda yakin ingin menghapus ulasan Anda?")
            .setPositiveButton("Hapus") { _, _ ->
                lifecycleScope.launch {
                    val res = bookRepository.deleteReview(review.id, bookId, currentUid)
                    res.fold(
                        onSuccess = {
                            Toast.makeText(this@BookDetailActivity, "Ulasan berhasil dihapus", Toast.LENGTH_SHORT).show()
                            refreshBook()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@BookDetailActivity, Constants.translateError(e, "Ulasan gagal dihapus. Coba lagi."), Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Perbarui tombol ulasan: terbuka bila pengguna pernah meminjam, pakai Sesi Kilat, atau membaca lewat E-Pustaka Plus.
    private fun updateReviewEligibility() {
        canWriteReview = hasBorrowedBook || hasReadWithPlus
        binding.btnAddReview.visibility = if (canWriteReview) View.VISIBLE else View.GONE
        binding.tvReviewEligibilityNotice.visibility = if (canWriteReview) View.GONE else View.VISIBLE
    }

    // Segarkan data buku, status aktif E-Pustaka Plus, dan cek riwayat baca Plus untuk syarat ulasan.
    override fun onResume() {
        super.onResume()
        refreshBook()
        if (EpustakaApi.configured && authRepository.currentUser != null) {
            val api = EpustakaApi()
            lifecycleScope.launch {
                try {
                    val plus = api.get("/plus")
                    binding.btnPlusRead.visibility = if (plus.optLong("endsAt") > plus.optLong("serverNow")) {
                        View.VISIBLE
                    } else View.GONE
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    binding.btnPlusRead.visibility = View.GONE
                }
                try {
                    val history = api.get("/reader/history").optJSONArray("books")
                    var readViaPlus = false
                    if (history != null) {
                        for (i in 0 until history.length()) {
                            if (history.optJSONObject(i)?.optString("id") == bookId) {
                                readViaPlus = true
                                break
                            }
                        }
                    }
                    if (readViaPlus) {
                        hasReadWithPlus = true
                        updateReviewEligibility()
                    }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Abaikan sementara jika gagal mengambil riwayat baca Plus.
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        bookDeletedListener?.remove()
        bookDeletedListener = null
    }
}
