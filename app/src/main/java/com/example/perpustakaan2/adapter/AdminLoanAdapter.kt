package com.example.perpustakaan2.adapter

// Adapter daftar peminjaman aktif yang dipantau dari sisi admin.
// Dipakai di AdminLoansActivity dengan layout item_admin_loan dan model Loan.
// Menampilkan nama peminjam, sisa waktu pinjam, progres baca, serta tombol paksa kembalikan.

import com.example.perpustakaan2.data.model.demoLabel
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
import com.example.perpustakaan2.util.LoanCountdown

class AdminLoanAdapter(
    private val onForceReturnClick: (Loan) -> Unit
) : ListAdapter<Loan, AdminLoanAdapter.AdminLoanViewHolder>(LoanDiffCallback()) {

    private var userNames: Map<String, String> = emptyMap()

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

        private val countdown = LoanCountdown(binding.tvAdminLoanDueDate)

        fun bind(loan: Loan) {
            binding.tvAdminLoanTitle.text = loan.judulBuku

            // Pakai nama asli peminjam kalau tersedia, kalau belum fallback ke userId.
            val borrower = userNames[loan.userId]?.takeIf { it.isNotBlank() } ?: loan.userId
            binding.tvAdminLoanBorrower.text = "Peminjam: $borrower"

            binding.tvAdminLoanType.text = when {
                loan.demoSeconds > 0 -> loan.demoLabel
                loan.tipe == Constants.TIPE_KILAT -> "Sesi Kilat 2 Jam"
                loan.status == Constants.STATUS_DIPERPANJANG -> "Diperpanjang"
                else -> "Reguler 7 Hari"
            }

            countdown.bind(loan.tanggalJatuhTempo)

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
