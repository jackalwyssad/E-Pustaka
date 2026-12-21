// Pembaca PDF lokal berbasis PdfRendererHelper untuk mode non-protected (cuplikan, pinjaman reguler, dan sesi kilat).
// Terhubung ke BookRepository, LoanRepository, AuthRepository, Firestore koleksi books, dan mengalihkan ke SecureReaderActivity saat protectedBuild aktif.
package com.example.perpustakaan2.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.CountDownTimer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.BookRepository
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.databinding.ActivityPdfReaderBinding
import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.PdfRendererHelper
import com.google.android.material.slider.Slider
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

class PdfReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
        const val EXTRA_BOOK_TITLE = "extra_book_title"
        const val EXTRA_PDF_URL = "extra_pdf_url"
        const val EXTRA_IS_PREVIEW = "extra_is_preview"
        const val EXTRA_MAX_PREVIEW_PERCENT = "extra_max_preview_percent"
        const val EXTRA_LOAN_ID = "extra_loan_id"
        const val EXTRA_START_PAGE = "extra_start_page"
        const val EXTRA_IS_KILAT = "extra_is_kilat"
        const val EXTRA_DUE_DATE = "extra_due_date"

        private const val PREFS_BOOKMARKS = "epustaka_bookmarks"
        private const val MIN_ZOOM = 1.0f
        private const val MAX_ZOOM = 4.0f
        private const val DOUBLE_TAP_ZOOM = 2.2f
        private const val ZOOM_ACTIVE_THRESHOLD = 1.05f
    }

    private lateinit var binding: ActivityPdfReaderBinding
    private lateinit var pdfHelper: PdfRendererHelper

    private val authRepository = AuthRepository()
    private val bookRepository = BookRepository()
    private val loanRepository = LoanRepository()

    private var bookId: String = ""
    private var bookTitle: String = ""
    private var pdfUrl: String = ""
    private var isPreview: Boolean = false
    private var maxPreviewPercent: Int = 100
    private var loanId: String = ""
    private var startPage: Int = 1
    private var isKilat: Boolean = false
    private var dueDate: Long = 0L
    private var kilatTimer: CountDownTimer? = null
    private var bookDeletedListener: ListenerRegistration? = null
    private var renderJob: Job? = null

    private var currentPageIndex: Int = 0
    private var totalPages: Int = 0
    private var maxAllowedPageIndex: Int = 0
    private var isDarkMode: Boolean = false

    private var scaleFactor: Float = 1.0f
    private lateinit var scaleGestureDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Pada build terlindungi, alihkan pembacaan ke SecureReaderActivity agar halaman dirender lewat server.
        if (com.example.perpustakaan2.data.repository.EpustakaApi.protectedBuild) {
            startActivity(SecureReaderActivity.open(
                this,
                intent.getStringExtra(EXTRA_BOOK_ID).orEmpty(),
                if (intent.getBooleanExtra(EXTRA_IS_PREVIEW, false)) "preview" else "loan",
                intent.getIntExtra(EXTRA_START_PAGE, 1)
            ))
            finish()
            return
        }
        binding = ActivityPdfReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        bookId = intent.getStringExtra(EXTRA_BOOK_ID) ?: ""
        bookTitle = intent.getStringExtra(EXTRA_BOOK_TITLE) ?: "Membaca Buku"
        pdfUrl = intent.getStringExtra(EXTRA_PDF_URL) ?: ""
        isPreview = intent.getBooleanExtra(EXTRA_IS_PREVIEW, false)
        maxPreviewPercent = intent.getIntExtra(EXTRA_MAX_PREVIEW_PERCENT, 100)
        loanId = intent.getStringExtra(EXTRA_LOAN_ID) ?: ""
        startPage = intent.getIntExtra(EXTRA_START_PAGE, 1).coerceAtLeast(1)
        isKilat = intent.getBooleanExtra(EXTRA_IS_KILAT, false)
        dueDate = intent.getLongExtra(EXTRA_DUE_DATE, 0L)

        pdfHelper = PdfRendererHelper(this)

        setupToolbar()
        setupControls()
        setupZoomAndGestures()
        setupKilatTimer()
        observeBookDeletion()
        resolveAndLoadPdf()
    }

    // Pantau dokumen buku secara realtime agar pembaca langsung diberi tahu jika buku dihapus admin.
    private fun observeBookDeletion() {
        if (bookId.isBlank()) return
        var bookExistedInFirestore = false
        bookDeletedListener = FirebaseFirestore.getInstance()
            .collection(Constants.COLLECTION_BOOKS)
            .document(bookId)
            .addSnapshotListener { snapshot, error ->
                if (error == null && snapshot != null) {
                    if (snapshot.exists()) {
                        bookExistedInFirestore = true
                    } else if (bookExistedInFirestore) {
                        showBookDeletedDialog()
                    }
                }
            }
    }

    private fun showBookDeletedDialog() {
        if (isFinishing || isDestroyed) return
        kilatTimer?.cancel()
        AlertDialog.Builder(this)
            .setTitle("Buku Tidak Tersedia")
            .setMessage("Maaf, buku ini telah dihapus oleh Admin dari perpustakaan sehingga tidak dapat dibaca lagi.")
            .setPositiveButton("Mengerti") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    // Pasang judul toolbar, tombol kembali, tombol kembalikan buku, bookmark, dan mode gelap pembaca.
    private fun setupToolbar() {
        binding.toolbarReader.title = if (isPreview) "$bookTitle (Cuplikan 20%)" else bookTitle
        binding.toolbarReader.setNavigationOnClickListener { finish() }

        if (loanId.isNotBlank()) {
            binding.btnReturnFromReader.visibility = View.VISIBLE
            binding.btnReturnFromReader.setOnClickListener {
                val title = if (isKilat) "Akhiri Sesi Kilat?" else "Kembalikan Buku?"
                val msg = if (isKilat) {
                    "Apakah Anda ingin mengakhiri Sesi Baca Kilat sekarang dan mengembalikan buku?"
                } else {
                    "Apakah Anda ingin mengembalikan buku ini sekarang?"
                }
                AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(msg)
                    .setPositiveButton("Ya, Kembalikan") { _, _ ->
                        lifecycleScope.launch {
                            loanRepository.returnBook(loanId)
                            Toast.makeText(this@PdfReaderActivity, "Buku berhasil dikembalikan", Toast.LENGTH_SHORT).show()
                            finish()
                        }
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
        } else {
            binding.btnReturnFromReader.visibility = View.GONE
        }

        binding.btnBookmarkPage.setOnClickListener {
            toggleBookmarkForCurrentPage()
        }

        binding.btnBookmarkList.setOnClickListener {
            showBookmarkListDialog()
        }

        binding.btnToggleReaderDark.setOnClickListener {
            isDarkMode = !isDarkMode
            val bg = if (isDarkMode) Color.parseColor("#121212") else Color.parseColor("#FAF6F0")
            binding.layoutPdfRoot.setBackgroundColor(bg)
            binding.btnToggleReaderDark.setImageResource(
                if (isDarkMode) R.drawable.ic_visibility else R.drawable.ic_visibility_off
            )
        }

        updateBookmarkIcon()
    }

    // Jalankan hitung mundur sesi baca kilat dan kembalikan buku otomatis saat waktu habis.
    private fun setupKilatTimer() {
        if (!isKilat || dueDate <= 0L) return

        val now = System.currentTimeMillis()
        val remaining = dueDate - now

        if (remaining <= 0) {
            AlertDialog.Builder(this)
                .setTitle("Waktu Sesi Kilat Habis")
                .setMessage("Waktu Sesi Baca Kilat telah berakhir. Buku telah otomatis dikembalikan.")
                .setPositiveButton("OK") { _, _ ->
                    lifecycleScope.launch {
                        if (loanId.isNotBlank()) loanRepository.returnIfDue(loanId)
                        finish()
                    }
                }
                .setCancelable(false)
                .show()
            return
        }

        kilatTimer = object : CountDownTimer(remaining, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                val totalSeconds = millisUntilFinished / 1000
                val hours = totalSeconds / 3600
                val minutes = (totalSeconds % 3600) / 60
                val seconds = totalSeconds % 60
                binding.toolbarReader.subtitle = String.format("⏱️ Sisa Sesi Kilat: %02d:%02d:%02d", hours, minutes, seconds)
            }

            override fun onFinish() {
                binding.toolbarReader.subtitle = "⏱️ Sesi Kilat Berakhir"
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@PdfReaderActivity)
                        .setTitle("Waktu Sesi Kilat Habis")
                        .setMessage("Waktu Sesi Baca Kilat Anda telah berakhir. Buku telah otomatis dikembalikan.")
                        .setPositiveButton("OK") { _, _ ->
                            lifecycleScope.launch {
                                if (loanId.isNotBlank()) loanRepository.returnIfDue(loanId)
                                finish()
                            }
                        }
                        .setCancelable(false)
                        .show()
                }
            }
        }.start()
    }

    // Atur tombol navigasi halaman, area tap kiri/kanan, dan slider perpindahan halaman.
    private fun setupControls() {
        binding.btnPrevPage.setOnClickListener {
            if (currentPageIndex > 0) {
                renderPage(currentPageIndex - 1)
            }
        }

        binding.btnNextPage.setOnClickListener {
            if (currentPageIndex < maxAllowedPageIndex) {
                renderPage(currentPageIndex + 1)
            } else if (isPreview && currentPageIndex >= maxAllowedPageIndex) {
                Toast.makeText(this, "Batas cuplikan gratis (20%) tercapai. Pinjam buku untuk membaca penuh.", Toast.LENGTH_SHORT).show()
            }
        }

        binding.viewTapPrev.setOnClickListener {
            if (scaleFactor <= ZOOM_ACTIVE_THRESHOLD && currentPageIndex > 0) {
                renderPage(currentPageIndex - 1)
            }
        }

        binding.viewTapNext.setOnClickListener {
            if (scaleFactor <= ZOOM_ACTIVE_THRESHOLD) {
                if (currentPageIndex < maxAllowedPageIndex) {
                    renderPage(currentPageIndex + 1)
                } else if (isPreview && currentPageIndex >= maxAllowedPageIndex) {
                    Toast.makeText(this, "Batas cuplikan gratis (20%) tercapai. Pinjam buku untuk membaca penuh.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.sliderPage.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                try {
                    val target = (slider.value.toInt() - 1).coerceIn(0, maxAllowedPageIndex)
                    renderPage(target)
                } catch (_: Exception) {}
            }
        })
    }

    // Tangani gestur pinch-to-zoom, ketuk ganda untuk zoom cepat, tap ganti halaman, dan geser layar saat diperbesar.
    @SuppressLint("ClickableViewAccessibility")
    private fun setupZoomAndGestures() {
        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
                    applyZoomAndClampTranslation()
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    if (scaleFactor <= ZOOM_ACTIVE_THRESHOLD) {
                        resetZoom(animate = true)
                    }
                }
            }
        )

        gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (scaleFactor <= ZOOM_ACTIVE_THRESHOLD) {
                        val width = binding.ivPdfPage.width
                        if (width > 0) {
                            when {
                                e.x < width * 0.35f -> binding.viewTapPrev.performClick()
                                e.x > width * 0.65f -> binding.viewTapNext.performClick()
                            }
                        }
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (scaleFactor > ZOOM_ACTIVE_THRESHOLD) {
                        resetZoom(animate = true)
                    } else {
                        scaleFactor = DOUBLE_TAP_ZOOM
                        val w = binding.ivPdfPage.width
                        val h = binding.ivPdfPage.height
                        val maxDx = (w * (scaleFactor - 1f)) / 2f
                        val maxDy = (h * (scaleFactor - 1f)) / 2f
                        val targetTx = ((w / 2f - e.x) * (scaleFactor - 1f)).coerceIn(-maxDx, maxDx)
                        val targetTy = ((h / 2f - e.y) * (scaleFactor - 1f)).coerceIn(-maxDy, maxDy)
                        binding.ivPdfPage.animate().cancel()
                        binding.ivPdfPage.animate()
                            .scaleX(scaleFactor)
                            .scaleY(scaleFactor)
                            .translationX(targetTx)
                            .translationY(targetTy)
                            .setDuration(200)
                            .start()
                    }
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (scaleFactor > ZOOM_ACTIVE_THRESHOLD && !scaleGestureDetector.isInProgress) {
                        binding.ivPdfPage.translationX -= distanceX
                        binding.ivPdfPage.translationY -= distanceY
                        clampTranslation()
                        return true
                    }
                    return false
                }
            }
        )

        binding.ivPdfPage.setOnTouchListener { _, event ->
            scaleGestureDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun applyZoomAndClampTranslation() {
        binding.ivPdfPage.animate().cancel()
        binding.ivPdfPage.scaleX = scaleFactor
        binding.ivPdfPage.scaleY = scaleFactor
        clampTranslation()
    }

    private fun clampTranslation() {
        val maxDx = (binding.ivPdfPage.width * (scaleFactor - 1f)).coerceAtLeast(0f) / 2f
        val maxDy = (binding.ivPdfPage.height * (scaleFactor - 1f)).coerceAtLeast(0f) / 2f
        binding.ivPdfPage.translationX = binding.ivPdfPage.translationX.coerceIn(-maxDx, maxDx)
        binding.ivPdfPage.translationY = binding.ivPdfPage.translationY.coerceIn(-maxDy, maxDy)
    }

    private fun resetZoom(animate: Boolean) {
        scaleFactor = MIN_ZOOM
        binding.ivPdfPage.animate().cancel()
        if (animate) {
            binding.ivPdfPage.animate()
                .scaleX(MIN_ZOOM)
                .scaleY(MIN_ZOOM)
                .translationX(0f)
                .translationY(0f)
                .setDuration(180)
                .start()
        } else {
            binding.ivPdfPage.scaleX = MIN_ZOOM
            binding.ivPdfPage.scaleY = MIN_ZOOM
            binding.ivPdfPage.translationX = 0f
            binding.ivPdfPage.translationY = 0f
        }
    }

    private fun getBookmarkKey(): String {
        val uid = authRepository.currentUser?.uid ?: "guest"
        val safeBookId = bookId.ifBlank { pdfUrl.hashCode().toString() }
        return "bookmarks_${uid}_$safeBookId"
    }

    private fun getBookmarkedPages(): MutableSet<Int> {
        val prefs = getSharedPreferences(PREFS_BOOKMARKS, Context.MODE_PRIVATE)
        val raw = prefs.getStringSet(getBookmarkKey(), emptySet()) ?: emptySet()
        return raw.mapNotNull { it.toIntOrNull() }.filter { it >= 1 }.toMutableSet()
    }

    private fun saveBookmarkedPages(pages: Set<Int>) {
        val prefs = getSharedPreferences(PREFS_BOOKMARKS, Context.MODE_PRIVATE)
        prefs.edit()
            .putStringSet(getBookmarkKey(), pages.map { it.toString() }.toSet())
            .apply()
    }

    private fun updateBookmarkIcon() {
        val currentPage = currentPageIndex + 1
        val isBookmarked = totalPages > 0 && getBookmarkedPages().contains(currentPage)
        val tintColor = ContextCompat.getColor(
            this,
            if (isBookmarked) R.color.gold_star else R.color.text_primary
        )
        ImageViewCompat.setImageTintList(binding.btnBookmarkPage, ColorStateList.valueOf(tintColor))
    }

    // Simpan atau hapus nomor halaman aktif pada daftar bookmark lokal (SharedPreferences per user dan buku).
    private fun toggleBookmarkForCurrentPage() {
        if (totalPages <= 0) {
            Toast.makeText(this, "Dokumen belum siap", Toast.LENGTH_SHORT).show()
            return
        }
        val currentPage = currentPageIndex + 1
        val bookmarks = getBookmarkedPages()
        val added = if (bookmarks.contains(currentPage)) {
            bookmarks.remove(currentPage)
            false
        } else {
            bookmarks.add(currentPage)
            true
        }
        saveBookmarkedPages(bookmarks)
        updateBookmarkIcon()
        val msg = if (added) {
            "Halaman $currentPage ditandai ke bookmark"
        } else {
            "Bookmark halaman $currentPage dihapus"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun showBookmarkListDialog() {
        val pages = getBookmarkedPages().sorted()
        if (pages.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Daftar Bookmark")
                .setMessage("Belum ada halaman yang ditandai untuk buku ini.")
                .setPositiveButton("Tutup", null)
                .show()
            return
        }

        val items = pages.map { "Halaman $it" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Daftar Bookmark")
            .setItems(items) { _, which ->
                if (totalPages <= 0) return@setItems
                val targetPage = pages[which]
                val targetIndex = targetPage - 1
                if (targetIndex > maxAllowedPageIndex) {
                    Toast.makeText(
                        this,
                        "Halaman $targetPage berada di luar batas cuplikan.",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    renderPage(targetIndex)
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // Ambil URL PDF terbaru dari Firestore lalu buka dokumen dan hitung batas halaman (penuh atau cuplikan 20%).
    private fun resolveAndLoadPdf() {
        binding.pbPdfLoading.visibility = View.VISIBLE

        lifecycleScope.launch {
            // Selalu ambil informasi buku terbaru dari database jika bookId tersedia
            // Ini memastikan jika buku baru saja di-edit dengan PDF baru oleh admin, PDF terbaru yang akan dibuka
            if (bookId.isNotBlank()) {
                val bookRes = bookRepository.getBookById(bookId)
                val book = bookRes.getOrNull()
                if (bookRes.isSuccess && book == null) {
                    binding.pbPdfLoading.visibility = View.GONE
                    showBookDeletedDialog()
                    return@launch
                }
                if (book != null && book.urlPdf.isNotBlank()) {
                    pdfUrl = book.urlPdf
                    if (book.judul.isNotBlank()) {
                        bookTitle = book.judul
                        binding.toolbarReader.title = if (isPreview) "$bookTitle (Cuplikan 20%)" else bookTitle
                    }
                }
            }

            // Buka PDF melalui PdfRendererHelper
            val result = pdfHelper.openPdfFromUrl(pdfUrl)
            binding.pbPdfLoading.visibility = View.GONE

            result.fold(
                onSuccess = { count ->
                    totalPages = count.coerceAtLeast(1)
                    maxAllowedPageIndex = if (isPreview) {
                        ((totalPages * maxPreviewPercent / 100) - 1).coerceAtLeast(0)
                    } else {
                        totalPages - 1
                    }

                    // Pencegahan Crash: Material Slider mensyaratkan valueFrom < valueTo
                    if (totalPages > 1) {
                        try {
                            binding.sliderPage.visibility = View.VISIBLE
                            binding.sliderPage.valueFrom = 1f
                            binding.sliderPage.valueTo = totalPages.toFloat()
                            binding.sliderPage.stepSize = 1f
                        } catch (e: Exception) {
                            binding.sliderPage.visibility = View.GONE
                        }
                    } else {
                        binding.sliderPage.visibility = View.GONE
                    }

                    // Buka halaman terakhir jika melanjutkan baca
                    val initialIndex = (startPage - 1).coerceIn(0, maxAllowedPageIndex)
                    renderPage(initialIndex)
                },
                onFailure = { e ->
                    binding.tvPageIndicator.text = Constants.translateError(e, "Buku belum bisa dibuka. Coba lagi.")
                    binding.sliderPage.visibility = View.GONE
                    binding.btnPrevPage.isEnabled = false
                    binding.btnNextPage.isEnabled = false
                    binding.btnBookmarkPage.isEnabled = false
                }
            )
        }
    }

    // Render satu halaman PDF ke ImageView lalu sinkronkan halaman terakhir ke pinjaman Firestore.
    private fun renderPage(pageIndex: Int) {
        resetZoom(animate = false)
        currentPageIndex = pageIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        val displayPage = currentPageIndex + 1
        binding.tvPageIndicator.text = "Halaman $displayPage / $totalPages"
        updateBookmarkIcon()

        // Update Slider aman
        if (totalPages > 1 && binding.sliderPage.visibility == View.VISIBLE) {
            try {
                binding.sliderPage.value = displayPage.toFloat().coerceIn(binding.sliderPage.valueFrom, binding.sliderPage.valueTo)
            } catch (_: Exception) {}
        }

        binding.btnPrevPage.isEnabled = currentPageIndex > 0
        binding.btnNextPage.isEnabled = currentPageIndex < maxAllowedPageIndex

        val targetPageIndex = currentPageIndex
        renderJob?.cancel()
        renderJob = lifecycleScope.launch {
            try {
                val bitmap = pdfHelper.renderPage(targetPageIndex)
                if (bitmap == null || isFinishing || isDestroyed) return@launch
                binding.ivPdfPage.setImageBitmap(bitmap)
            } catch (_: Exception) { return@launch }

            if (isPreview) return@launch
            // Sinkronisasi kemajuan baca ke Firebase jika membaca buku pinjaman
            val uid = authRepository.currentUser?.uid
            if (uid != null && loanId.isNotBlank()) {
                if (loanRepository.updateReadingProgress(loanId, uid, displayPage, totalPages).isFailure &&
                    isActive) {
                    Toast.makeText(this@PdfReaderActivity, "Progres baca belum tersimpan.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        kilatTimer?.cancel()
        kilatTimer = null
        bookDeletedListener?.remove()
        bookDeletedListener = null
        if (::pdfHelper.isInitialized) pdfHelper.close()
    }
}
