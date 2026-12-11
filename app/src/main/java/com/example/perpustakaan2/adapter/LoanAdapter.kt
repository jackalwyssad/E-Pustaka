package com.example.perpustakaan2.adapter

// Adapter daftar peminjaman buku untuk rak buku aktif maupun halaman riwayat baca.
// Dipakai di BookshelfFragment (mode aktif) dan ReadingHistoryActivity (isHistoryMode = true)
// dengan layout item_loan serta model Loan.

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.databinding.ItemLoanBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LoanAdapter(
    private val isHistoryMode: Boolean = false,
    private val onReadClick: (Loan) -> Unit,
    private val onReturnClick: ((Loan) -> Unit)? = null,
    private val onExtendClick: ((Loan) -> Unit)? = null
) : ListAdapter<Loan, LoanAdapter.LoanViewHolder>(LoanDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LoanViewHolder {
        val binding = ItemLoanBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return LoanViewHolder(binding)
    }

    override fun onBindViewHolder(holder: LoanViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class LoanViewHolder(private val binding: ItemLoanBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(loan: Loan) {
            val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.forLanguageTag("id-ID"))
            binding.tvLoanTitle.text = loan.judulBuku

            // Mode riwayat menampilkan status akhir pinjaman; tombol baca/kembali cuma muncul kalau masih aktif.
            if (isHistoryMode) {
                val isStillActive = loan.status == com.example.perpustakaan2.util.Constants.STATUS_AKTIF ||
                    loan.status == com.example.perpustakaan2.util.Constants.STATUS_DIPERPANJANG

                if (loan.status == com.example.perpustakaan2.util.Constants.STATUS_BUKU_DIHAPUS) {
                    binding.tvLoanStatus.text = "STATUS: BUKU DIHAPUS ADMIN"
                } else {
                    binding.tvLoanStatus.text = "STATUS: ${loan.status.uppercase()}"
                }

                if (isStillActive) {
                    binding.btnReadLoan.visibility = android.view.View.VISIBLE
                    binding.btnReadLoan.text = "Lanjut Baca"
                    binding.btnReturnLoan.visibility = android.view.View.VISIBLE
                    binding.btnReturnLoan.text = if (loan.tipe == com.example.perpustakaan2.util.Constants.TIPE_KILAT) {
                        "Akhiri Sesi"
                    } else {
                        "Kembalikan"
                    }
                } else {
                    binding.btnReadLoan.visibility = android.view.View.GONE
                    binding.btnReturnLoan.visibility = android.view.View.GONE
                }
                binding.tvLoanDueDate.text = "Dipinjam: ${dateFormat.format(Date(loan.tanggalPinjam))} (${loan.tipe.uppercase()})"
                binding.tvReadingProgress.text = "Terakhir dibaca: Hal ${loan.halamanTerakhir}"
                binding.btnExtendLoan.visibility = android.view.View.GONE
            } else {
                // Mode rak aktif: bedakan tampilan sesi kilat 2 jam dan pinjaman reguler 7 hari.
                if (loan.tipe == com.example.perpustakaan2.util.Constants.TIPE_KILAT) {
                    val remainingMillis = loan.tanggalJatuhTempo - System.currentTimeMillis()
                    if (remainingMillis <= 0) {
                        binding.tvLoanStatus.text = "SESI KILAT (KEDALUWARSA)"
                        binding.tvLoanDueDate.text = "Waktu 2 jam telah habis. Sedang proses pengembalian."
                    } else {
                        val hours = remainingMillis / (3600 * 1000)
                        val minutes = (remainingMillis % (3600 * 1000)) / (60 * 1000)
                        binding.tvLoanStatus.text = "SESI KILAT (2 JAM)"
                        binding.tvLoanDueDate.text = "Sisa Waktu: $hours jam $minutes menit"
                    }
                    binding.btnReturnLoan.text = "Akhiri Sesi"
                } else {
                    binding.tvLoanStatus.text = if (loan.status == com.example.perpustakaan2.util.Constants.STATUS_DIPERPANJANG) {
                        "PINJAMAN DIPERPANJANG"
                    } else {
                        "PINJAMAN AKTIF (7 HARI)"
                    }
                    val dueStr = dateFormat.format(Date(loan.tanggalJatuhTempo))
                    binding.tvLoanDueDate.text = "Jatuh tempo: $dueStr"
                    binding.btnReturnLoan.text = "Kembalikan"
                }
                binding.tvReadingProgress.text = "Progres: Halaman ${loan.halamanTerakhir} dari ${if (loan.jumlahHalaman > 0) loan.jumlahHalaman else '?'}"
                binding.btnReturnLoan.visibility = android.view.View.VISIBLE
                binding.btnReadLoan.text = "Lanjut Baca (Hal ${loan.halamanTerakhir})"
                // Perpanjangan hanya tersedia untuk pinjaman reguler yang statusnya masih aktif.
                val canExtend = loan.tipe == com.example.perpustakaan2.util.Constants.TIPE_PINJAM &&
                    loan.status == com.example.perpustakaan2.util.Constants.STATUS_AKTIF
                binding.btnExtendLoan.visibility = if (canExtend) android.view.View.VISIBLE else android.view.View.GONE
            }

            if (loan.urlSampul.isNotEmpty()) {
                binding.ivLoanCover.load(loan.urlSampul) { crossfade(true) }
            } else {
                binding.ivLoanCover.setImageResource(R.drawable.ic_book)
            }

            // Hubungkan tombol baca, kembalikan/akhiri sesi, dan perpanjang ke callback.
            binding.btnReadLoan.setOnClickListener { onReadClick(loan) }
            binding.btnReturnLoan.setOnClickListener { onReturnClick?.invoke(loan) }
            binding.btnExtendLoan.setOnClickListener { onExtendClick?.invoke(loan) }
        }
    }

    class LoanDiffCallback : DiffUtil.ItemCallback<Loan>() {
        override fun areItemsTheSame(oldItem: Loan, newItem: Loan): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Loan, newItem: Loan): Boolean = oldItem == newItem
    }
}
