package com.example.perpustakaan2.ui.fragment

import com.example.perpustakaan2.data.model.extensionText
import com.example.perpustakaan2.util.Constants
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.adapter.HistoryEntry
import com.example.perpustakaan2.adapter.LoanAdapter
import com.example.perpustakaan2.adapter.PlusReadingEntry
import com.example.perpustakaan2.adapter.QueueAdapter
import com.example.perpustakaan2.adapter.ReadingHistoryAdapter
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.BookRepository
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.data.repository.QueueRepository
import com.example.perpustakaan2.databinding.FragmentBookshelfBinding
import com.example.perpustakaan2.ui.BookDetailActivity
import com.example.perpustakaan2.ui.PdfReaderActivity
import com.example.perpustakaan2.ui.SecureReaderActivity
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// Tab Rak Buku di MainActivity untuk melihat daftar pinjaman aktif dan antrean buku milik pengguna.
// Memakai layout fragment_bookshelf.xml dengan LoanAdapter dan QueueAdapter.
// Terhubung ke AuthRepository, BookRepository, LoanRepository, QueueRepository, serta membuka PdfReaderActivity saat baca buku.
class BookshelfFragment : Fragment() {

    private var _binding: FragmentBookshelfBinding? = null
    private val binding get() = _binding!!

    private val authRepository = AuthRepository()
    private val bookRepository = BookRepository()
    private val loanRepository = LoanRepository()
    private val queueRepository = QueueRepository()
    private val api = EpustakaApi()

    private lateinit var loanAdapter: LoanAdapter
    private lateinit var queueAdapter: QueueAdapter
    private lateinit var plusHistoryAdapter: ReadingHistoryAdapter

    private var currentLoans: List<Loan> = emptyList()
    private var currentQueues: List<QueueEntry> = emptyList()
    private var currentPlusHistory: List<PlusReadingEntry> = emptyList()
    private var isPlusActive: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBookshelfBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupRecyclerViews()
        setupTabs()
        observeData()
    }

    // Siapkan daftar pinjaman aktif (baca, kembalikan, perpanjang) dan daftar antrean (klaim, batal).
    private fun setupRecyclerViews() {
        loanAdapter = LoanAdapter(
            onReadClick = { loan ->
                val intent = Intent(requireContext(), PdfReaderActivity::class.java).apply {
                    putExtra(PdfReaderActivity.EXTRA_BOOK_ID, loan.bookId)
                    putExtra(PdfReaderActivity.EXTRA_BOOK_TITLE, loan.judulBuku)
                    putExtra(PdfReaderActivity.EXTRA_PDF_URL, loan.urlPdf)
                    putExtra(PdfReaderActivity.EXTRA_LOAN_ID, loan.id)
                    putExtra(PdfReaderActivity.EXTRA_START_PAGE, loan.halamanTerakhir)
                    putExtra(PdfReaderActivity.EXTRA_IS_KILAT, loan.tipe == com.example.perpustakaan2.util.Constants.TIPE_KILAT)
                    putExtra(PdfReaderActivity.EXTRA_DUE_DATE, loan.tanggalJatuhTempo)
                }
                startActivity(intent)
            },
            onReturnClick = { loan ->
                showReturnDialog(loan)
            },
            onExtendClick = { loan ->
                showExtendDialog(loan)
            }
        )
        binding.rvActiveLoans.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = loanAdapter
        }

        queueAdapter = QueueAdapter(
            onClaimClick = { queue ->
                claimQueue(queue)
            },
            onCancelClick = { queue ->
                showCancelQueueDialog(queue)
            }
        )
        binding.rvQueues.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = queueAdapter
        }

        plusHistoryAdapter = ReadingHistoryAdapter(
            onReadPlusClick = { entry ->
                val accessMode = if (isPlusActive) "plus" else "preview"
                if (!isPlusActive) {
                    Toast.makeText(
                        requireContext(),
                        "Masa aktif E-Pustaka Plus berakhir. Membuka mode cuplikan.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                startActivity(SecureReaderActivity.open(requireContext(), entry.bookId, accessMode, entry.page))
            },
            onOpenBookDetailClick = { bookId ->
                startActivity(
                    Intent(requireContext(), BookDetailActivity::class.java)
                        .putExtra(BookDetailActivity.EXTRA_BOOK_ID, bookId)
                )
            }
        )
        binding.rvPlusHistory.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = plusHistoryAdapter
        }
    }

    override fun onResume() {
        super.onResume()
        loadPlusHistory()
    }

    // Ganti tampilan list dan pesan kosong saat pengguna berpindah antara tab Pinjaman dan Antrean.
    private fun setupTabs() {
        binding.tabLayoutBookshelf.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                updateViewVisibility()
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    // Pantau daftar pinjaman aktif dan antrean pengguna secara real-time.
    private fun observeData() {
        val currentUser = authRepository.currentUser
        if (currentUser == null) {
            updateViewVisibility()
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            loanRepository.getActiveLoansFlow(currentUser.uid).collectLatest { loans ->
                currentLoans = loans
                loanAdapter.submitList(loans)
                updateViewVisibility()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            queueRepository.getUserQueuesFlow(currentUser.uid).collectLatest { queues ->
                currentQueues = queues
                queueAdapter.submitList(queues)
                updateViewVisibility()
            }
        }
    }

    // Muat daftar buku yang pernah dibaca dengan E-Pustaka Plus beserta status aktif keanggotaan.
    private fun loadPlusHistory() {
        if (!EpustakaApi.configured || authRepository.currentUser == null || _binding == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                try {
                    val plusState = api.get("/plus")
                    isPlusActive = plusState.optLong("endsAt") > plusState.optLong("serverNow")
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Tetap lanjut muat riwayat baca Plus.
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
                currentPlusHistory = parsed
                plusHistoryAdapter.submitList(parsed.map { HistoryEntry.PlusEntry(it) })
                updateViewVisibility()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Abaikan jika gagal memuat sementara.
            }
        }
    }

    // Atur visibilitas RecyclerView dan state kosong mengikuti tab yang sedang dipilih.
    private fun updateViewVisibility() {
        if (_binding == null) return
        when (binding.tabLayoutBookshelf.selectedTabPosition) {
            0 -> {
                binding.rvActiveLoans.visibility = if (currentLoans.isNotEmpty()) View.VISIBLE else View.GONE
                binding.rvQueues.visibility = View.GONE
                binding.rvPlusHistory.visibility = View.GONE
                binding.layoutEmptyBookshelf.visibility = if (currentLoans.isEmpty()) View.VISIBLE else View.GONE
                binding.tvEmptyTitle.text = "Belum Ada Buku Dipinjam"
                binding.tvEmptySubtitle.text = "Jelajahi beranda untuk meminjam buku atau membaca sesi kilat"
            }
            1 -> {
                binding.rvActiveLoans.visibility = View.GONE
                binding.rvQueues.visibility = if (currentQueues.isNotEmpty()) View.VISIBLE else View.GONE
                binding.rvPlusHistory.visibility = View.GONE
                binding.layoutEmptyBookshelf.visibility = if (currentQueues.isEmpty()) View.VISIBLE else View.GONE
                binding.tvEmptyTitle.text = "Belum Ada Antrian Buku"
                binding.tvEmptySubtitle.text = "Saat buku favorit Anda habis stok, Anda dapat bergabung dalam antrian"
            }
            else -> {
                binding.rvActiveLoans.visibility = View.GONE
                binding.rvQueues.visibility = View.GONE
                binding.rvPlusHistory.visibility = if (currentPlusHistory.isNotEmpty()) View.VISIBLE else View.GONE
                binding.layoutEmptyBookshelf.visibility = if (currentPlusHistory.isEmpty()) View.VISIBLE else View.GONE
                binding.tvEmptyTitle.text = "Belum Ada Riwayat Baca Plus"
                binding.tvEmptySubtitle.text = "Buku yang Anda baca lewat E-Pustaka Plus akan muncul di sini beserta halaman terakhirnya"
            }
        }
    }

    // Konfirmasi sebelum mengembalikan buku yang sedang dipinjam.
    private fun showReturnDialog(loan: Loan) {
        AlertDialog.Builder(requireContext())
            .setTitle("Kembalikan Buku")
            .setMessage("Apakah Anda yakin ingin mengembalikan buku \"${loan.judulBuku}\"?")
            .setPositiveButton("Kembalikan") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val result = loanRepository.returnBook(loan.id)
                    result.fold(
                        onSuccess = {
                            Toast.makeText(requireContext(), "Buku berhasil dikembalikan", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(requireContext(), Constants.translateError(e, "Buku gagal dikembalikan. Coba lagi."), Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Konfirmasi perpanjangan masa pinjam (hanya bisa 1 kali jika tanpa antrean).
    private fun showExtendDialog(loan: Loan) {
        AlertDialog.Builder(requireContext())
            .setTitle("Perpanjang Pinjaman")
            .setMessage("Perpanjang masa pinjam buku \"${loan.judulBuku}\" selama ${loan.extensionText}? (Hanya dapat dilakukan 1 kali jika tidak ada antrian)")
            .setPositiveButton("Perpanjang +${loan.extensionText}") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val result = loanRepository.extendLoan(loan.id)
                    result.fold(
                        onSuccess = {
                            Toast.makeText(requireContext(), "Pinjaman berhasil diperpanjang ${loan.extensionText}", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(requireContext(), Constants.translateError(e, "Pinjaman gagal diperpanjang. Coba lagi."), Toast.LENGTH_LONG).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Konfirmasi sebelum pengguna keluar dari antrean buku.
    private fun showCancelQueueDialog(queue: QueueEntry) {
        AlertDialog.Builder(requireContext())
            .setTitle("Batalkan Antrian")
            .setMessage("Apakah Anda yakin ingin keluar dari antrian buku \"${queue.judulBuku}\"?")
            .setPositiveButton("Batalkan Antrian") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val result = queueRepository.cancelQueue(queue.id, queue.bookId)
                    result.fold(
                        onSuccess = {
                            Toast.makeText(requireContext(), "Berhasil membatalkan antrian", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(requireContext(), Constants.translateError(e, "Antrean gagal dibatalkan. Coba lagi."), Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Ambil data buku terbaru lalu klaim antrean yang sudah tersedia menjadi pinjaman aktif.
    private fun claimQueue(queue: QueueEntry) {
        val uid = authRepository.currentUser?.uid ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val bookRes = bookRepository.getBookById(queue.bookId)
            val book = bookRes.getOrNull()
            if (book == null) {
                Toast.makeText(requireContext(), "Data buku tidak ditemukan", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val result = queueRepository.claimAvailableBook(queue.id, uid, book)
            result.fold(
                onSuccess = {
                    Toast.makeText(requireContext(), "Buku berhasil dipinjam dari antrian!", Toast.LENGTH_SHORT).show()
                },
                onFailure = { e ->
                    Toast.makeText(requireContext(), Constants.translateError(e, "Buku dari antrean gagal dipinjam. Coba lagi."), Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
