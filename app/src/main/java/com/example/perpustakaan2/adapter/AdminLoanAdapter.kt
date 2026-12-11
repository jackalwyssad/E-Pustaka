package com.example.perpustakaan2.adapter

// Adapter daftar peminjaman aktif yang dipantau dari sisi admin.
// Dipakai di AdminLoansActivity dengan layout item_admin_loan dan model Loan.
// Menampilkan nama peminjam, sisa waktu pinjam, progres baca, serta tombol paksa kembalikan.

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.databinding.ItemAdminLoanBinding
import com.example.perpustakaan2.util.Constants
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AdminLoanAdapter(
    private val onForceReturnClick: (Loan) -> Unit
) : ListAdapter<Loan, AdminLoanAdapter.AdminLoanViewHolder>(LoanDiffCallback()) {

    private var userNames: Map<String, String> = emptyMap()
    private val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.forLanguageTag("id-ID"))

    // Perbarui peta userId -> nama peminjam lalu muat ulang tampilan daftar.
    fun updateUserNames(names: Map<String, String>) {
        userNames = names
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AdminLoanViewHolder {
        val binding = ItemAdminLoanBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return AdminLoanViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AdminLoanViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AdminLoanViewHolder(
        private val binding: ItemAdminLoanBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(loan: Loan) {
            binding.tvAdminLoanTitle.text = loan.judulBuku

            // Pakai nama asli peminjam kalau tersedia, kalau belum fallback ke userId.
            val borrower = userNames[loan.userId]?.takeIf { it.isNotBlank() } ?: loan.userId
            binding.tvAdminLoanBorrower.text = "Peminjam: $borrower"

            binding.tvAdminLoanType.text = when {
                loan.tipe == Constants.TIPE_KILAT -> "Sesi Kilat 2 Jam"
                loan.status == Constants.STATUS_DIPERPANJANG -> "Diperpanjang"
                else -> "Reguler 7 Hari"
            }

            // Hitung sisa waktu sesi kilat (jam/menit) atau jatuh tempo pinjaman reguler (hari).
            val remainingMillis = loan.tanggalJatuhTempo - System.currentTimeMillis()
            binding.tvAdminLoanDueDate.text = if (loan.tipe == Constants.TIPE_KILAT) {
                if (remainingMillis <= 0L) {
                    "Kedaluwarsa"
                } else {
                    val hours = remainingMillis / Constants.MILLIS_PER_HOUR
                    val minutes = (remainingMillis % Constants.MILLIS_PER_HOUR) / 60_000L
                    "Sisa waktu: $hours jam $minutes menit"
                }
            } else {
                val dueStr = dateFormat.format(Date(loan.tanggalJatuhTempo))
                if (remainingMillis <= 0L) {
                    "Jatuh tempo: $dueStr (Terlambat)"
                } else {
                    val days = (remainingMillis / Constants.MILLIS_PER_DAY) + 1
                    "Jatuh tempo: $dueStr (Sisa $days hari)"
                }
            }

            val totalPagesText = if (loan.jumlahHalaman > 0) loan.jumlahHalaman.toString() else "?"
            binding.tvAdminLoanProgress.text = "Progres: Halaman ${loan.halamanTerakhir} dari $totalPagesText"

            if (loan.urlSampul.isNotEmpty()) {
                binding.ivAdminLoanCover.load(loan.urlSampul) { crossfade(true) }
            } else {
                binding.ivAdminLoanCover.setImageResource(R.drawable.ic_book)
            }

            // Pemicu pengembalian paksa oleh admin.
            binding.btnForceReturn.setOnClickListener {
                onForceReturnClick(loan)
            }
        }
    }

    class LoanDiffCallback : DiffUtil.ItemCallback<Loan>() {
        override fun areItemsTheSame(oldItem: Loan, newItem: Loan): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Loan, newItem: Loan): Boolean = oldItem == newItem
    }
}
