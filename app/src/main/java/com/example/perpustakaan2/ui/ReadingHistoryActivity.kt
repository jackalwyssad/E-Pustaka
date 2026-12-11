// Halaman riwayat peminjaman dan bacaan milik pengguna yang sedang masuk.
// Terhubung ke AuthRepository, LoanRepository, LoanAdapter, dan membuka PdfReaderActivity untuk pinjaman aktif.
package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.adapter.LoanAdapter
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.databinding.ActivityReadingHistoryBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ReadingHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReadingHistoryBinding
    private val authRepository = AuthRepository()
    private val loanRepository = LoanRepository()
    private lateinit var loanAdapter: LoanAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReadingHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        observeHistory()
    }

    private fun setupToolbar() {
        binding.toolbarHistory.setNavigationOnClickListener { finish() }
    }

    // Pasang adapter daftar riwayat dengan aksi buka buku (jika masih aktif) dan tombol kembalikan buku.
    private fun setupRecyclerView() {
        loanAdapter = LoanAdapter(
            isHistoryMode = true,
            onReadClick = { loan ->
                val isStillActive = loan.status == com.example.perpustakaan2.util.Constants.STATUS_AKTIF ||
                    loan.status == com.example.perpustakaan2.util.Constants.STATUS_DIPERPANJANG
                if (!isStillActive) {
                    android.widget.Toast.makeText(
                        this,
                        "Buku sudah dikembalikan. Pinjam kembali untuk membaca.",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    return@LoanAdapter
                }
                val intent = Intent(this, PdfReaderActivity::class.java).apply {
                    putExtra(PdfReaderActivity.EXTRA_BOOK_ID, loan.bookId)
                    putExtra(PdfReaderActivity.EXTRA_BOOK_TITLE, loan.judulBuku)
                    putExtra(PdfReaderActivity.EXTRA_PDF_URL, loan.urlPdf)
                }
                startActivity(intent)
            },
            onReturnClick = { loan ->
                showReturnDialog(loan)
            }
        )
        binding.rvHistory.apply {
            layoutManager = LinearLayoutManager(this@ReadingHistoryActivity)
            adapter = loanAdapter
        }
    }

    // Tampilkan konfirmasi sebelum mengembalikan buku atau mengakhiri sesi baca kilat.
    private fun showReturnDialog(loan: com.example.perpustakaan2.data.model.Loan) {
        val isKilat = loan.tipe == com.example.perpustakaan2.util.Constants.TIPE_KILAT
        val title = if (isKilat) "Akhiri Sesi Kilat" else "Kembalikan Buku"
        val message = if (isKilat) {
            "Apakah Anda ingin mengakhiri Sesi Baca Kilat untuk buku \"${loan.judulBuku}\" sekarang?"
        } else {
            "Apakah Anda yakin ingin mengembalikan buku \"${loan.judulBuku}\"?"
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(if (isKilat) "Akhiri Sesi" else "Kembalikan") { _, _ ->
                lifecycleScope.launch {
                    val result = loanRepository.returnBook(loan.id)
                    result.fold(
                        onSuccess = {
                            android.widget.Toast.makeText(
                                this@ReadingHistoryActivity,
                                if (isKilat) "Sesi kilat diakhiri & buku dikembalikan" else "Buku berhasil dikembalikan",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        },
                        onFailure = { e ->
                            android.widget.Toast.makeText(
                                this@ReadingHistoryActivity,
                                Constants.translateError(e, "Buku gagal dikembalikan. Coba lagi."),
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Dengarkan perubahan riwayat peminjaman user dari Firestore secara realtime.
    private fun observeHistory() {
        val uid = authRepository.currentUser?.uid ?: return

        lifecycleScope.launch {
            loanRepository.getLoanHistoryFlow(uid).collectLatest { loans ->
                loanAdapter.submitList(loans)
                binding.tvEmptyHistory.visibility = if (loans.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }
}
