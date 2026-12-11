// Halaman riwayat baca dan peminjaman milik pengguna (gabungan pinjaman reguler/kilat dan bacaan E-Pustaka Plus).
// Terhubung ke AuthRepository, LoanRepository, EpustakaApi (/reader/history, /plus), ReadingHistoryAdapter,
// BookDetailActivity, PdfReaderActivity, dan SecureReaderActivity.
package com.example.perpustakaan2.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.R
import com.example.perpustakaan2.adapter.HistoryEntry
import com.example.perpustakaan2.adapter.PlusReadingEntry
import com.example.perpustakaan2.adapter.ReadingHistoryAdapter
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.databinding.ActivityReadingHistoryBinding
import com.example.perpustakaan2.util.Constants
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ReadingHistoryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        const val TAB_ALL = 0
        const val TAB_LOANS = 1
        const val TAB_PLUS = 2

        fun open(context: Context, initialTab: Int = TAB_ALL): Intent =
            Intent(context, ReadingHistoryActivity::class.java)
                .putExtra(EXTRA_INITIAL_TAB, initialTab)
    }

    private lateinit var binding: ActivityReadingHistoryBinding
    private val authRepository = AuthRepository()
    private val loanRepository = LoanRepository()
    private val api = EpustakaApi()
    private lateinit var historyAdapter: ReadingHistoryAdapter

    private var loanList: List<Loan> = emptyList()
    private var plusList: List<PlusReadingEntry> = emptyList()
    private var isPlusActive: Boolean = false
    private var selectedTab: Int = TAB_ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReadingHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        selectedTab = intent.getIntExtra(EXTRA_INITIAL_TAB, TAB_ALL).coerceIn(TAB_ALL, TAB_PLUS)

        setupToolbarAndTabs()
        setupRecyclerView()
        observeLoanHistory()
    }

    override fun onStart() {
        super.onStart()
        loadPlusHistory()
    }

    private fun setupToolbarAndTabs() {
        binding.toolbarHistory.setNavigationOnClickListener { finish() }
        binding.swipeHistory.setColorSchemeColors(getColor(R.color.primary))
        binding.swipeHistory.setOnRefreshListener { loadPlusHistory() }

        binding.tabHistoryFilter.getTabAt(selectedTab)?.select()
        binding.tabHistoryFilter.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedTab = tab.position
                renderList()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    // Pasang adapter daftar riwayat gabungan (peminjaman & baca Plus) beserta aksi lanjut baca, kembalikan, dan detail/ulas.
    private fun setupRecyclerView() {
        historyAdapter = ReadingHistoryAdapter(
            onReadLoanClick = { loan ->
                val isStillActive = loan.status == Constants.STATUS_AKTIF ||
                    loan.status == Constants.STATUS_DIPERPANJANG
                if (!isStillActive) {
                    Toast.makeText(
                        this,
                        "Buku sudah dikembalikan. Pinjam kembali untuk membaca.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@ReadingHistoryAdapter
                }
                val intent = Intent(this, PdfReaderActivity::class.java).apply {
                    putExtra(PdfReaderActivity.EXTRA_BOOK_ID, loan.bookId)
                    putExtra(PdfReaderActivity.EXTRA_BOOK_TITLE, loan.judulBuku)
                    putExtra(PdfReaderActivity.EXTRA_PDF_URL, loan.urlPdf)
                    putExtra(PdfReaderActivity.EXTRA_LOAN_ID, loan.id)
                    putExtra(PdfReaderActivity.EXTRA_START_PAGE, loan.halamanTerakhir)
                    putExtra(PdfReaderActivity.EXTRA_IS_KILAT, loan.tipe == Constants.TIPE_KILAT)
                    putExtra(PdfReaderActivity.EXTRA_DUE_DATE, loan.tanggalJatuhTempo)
                }
                startActivity(intent)
            },
            onReturnLoanClick = { loan ->
                showReturnDialog(loan)
            },
            onReadPlusClick = { entry ->
                val accessMode = if (isPlusActive) "plus" else "preview"
                if (!isPlusActive) {
                    Toast.makeText(
                        this,
                        "Masa aktif E-Pustaka Plus berakhir. Membuka mode cuplikan.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                startActivity(SecureReaderActivity.open(this, entry.bookId, accessMode, entry.page))
            },
            onOpenBookDetailClick = { bookId ->
                startActivity(Intent(this, BookDetailActivity::class.java).putExtra(BookDetailActivity.EXTRA_BOOK_ID, bookId))
            }
        )
        binding.rvHistory.apply {
            layoutManager = LinearLayoutManager(this@ReadingHistoryActivity)
            adapter = historyAdapter
        }
    }

    // Tampilkan konfirmasi sebelum mengembalikan buku atau mengakhiri sesi baca kilat.
    private fun showReturnDialog(loan: Loan) {
        val isKilat = loan.tipe == Constants.TIPE_KILAT
        val title = if (isKilat) "Akhiri Sesi Kilat" else "Kembalikan Buku"
        val message = if (isKilat) {
            "Apakah Anda ingin mengakhiri Sesi Baca Kilat untuk buku \"${loan.judulBuku}\" sekarang?"
        } else {
            "Apakah Anda yakin ingin mengembalikan buku \"${loan.judulBuku}\"?"
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(if (isKilat) "Akhiri Sesi" else "Kembalikan") { _, _ ->
                lifecycleScope.launch {
                    val result = loanRepository.returnBook(loan.id)
                    result.fold(
                        onSuccess = {
                            Toast.makeText(
                                this@ReadingHistoryActivity,
                                if (isKilat) "Sesi kilat diakhiri & buku dikembalikan" else "Buku berhasil dikembalikan",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(
                                this@ReadingHistoryActivity,
                                Constants.translateError(e, "Buku gagal dikembalikan. Coba lagi."),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Dengarkan perubahan riwayat peminjaman user dari Firestore secara realtime.
    private fun observeLoanHistory() {
        val uid = authRepository.currentUser?.uid ?: return

        lifecycleScope.launch {
            loanRepository.getLoanHistoryFlow(uid).collectLatest { loans ->
                loanList = loans
                renderList()
            }
        }
    }

    // Ambil daftar buku yang dibaca dengan E-Pustaka Plus serta status aktif langganan dari server.
    private fun loadPlusHistory() {
        if (!EpustakaApi.configured || authRepository.currentUser == null) {
            binding.swipeHistory.isRefreshing = false
            return
        }
        lifecycleScope.launch {
            try {
                try {
                    val plusState = api.get("/plus")
                    isPlusActive = plusState.optLong("endsAt") > plusState.optLong("serverNow")
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Tetap lanjut muat riwayat meski pengecekan status Plus gagal sementara.
                }
                val records = api.get("/reader/history").optJSONArray("books")
                val parsed = mutableListOf<PlusReadingEntry>()
                if (records != null) {
                    for (i in 0 until records.length()) {
                        val obj = records.optJSONObject(i) ?: continue
                        val id = obj.optString("id")
                        if (id.isBlank()) continue
                        parsed.add(
                            PlusReadingEntry(
                                bookId = id,
                                title = obj.optString("title", "Buku"),
                                coverUrl = obj.optString("coverUrl"),
                                author = obj.optString("author"),
                                page = obj.optInt("page", 1).coerceAtLeast(1),
                                totalPages = obj.optInt("totalPages", 0).coerceAtLeast(0),
                                updatedAt = obj.optLong("updatedAt", 0L)
                            )
                        )
                    }
                }
                plusList = parsed
                renderList()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Jangan timpa daftar peminjaman jika riwayat Plus sementara gagal diambil.
            } finally {
                binding.swipeHistory.isRefreshing = false
            }
        }
    }

    // Susun dan saring daftar sesuai tab aktif (Semua, Peminjaman, atau Baca Plus).
    private fun renderList() {
        val items: List<HistoryEntry> = when (selectedTab) {
            TAB_LOANS -> loanList.map { HistoryEntry.LoanEntry(it) }
            TAB_PLUS -> plusList.map { HistoryEntry.PlusEntry(it) }
            else -> (loanList.map { HistoryEntry.LoanEntry(it) } + plusList.map { HistoryEntry.PlusEntry(it) })
                .sortedByDescending { it.sortTime }
        }
        historyAdapter.submitList(items)
        binding.tvEmptyHistory.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmptyHistory.text = when (selectedTab) {
            TAB_LOANS -> "Belum ada riwayat peminjaman buku."
            TAB_PLUS -> "Belum ada riwayat baca E-Pustaka Plus.\nBuka buku dengan E-Pustaka Plus agar progres baca tercatat di sini."
            else -> "Belum ada riwayat baca atau peminjaman buku."
        }
    }
}
