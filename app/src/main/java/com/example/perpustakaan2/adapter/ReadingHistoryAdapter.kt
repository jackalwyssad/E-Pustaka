package com.example.perpustakaan2.adapter

// Adapter gabungan untuk menampilkan riwayat peminjaman (reguler/kilat) dan riwayat baca E-Pustaka Plus.
// Memakai layout item_loan agar tampilan kartu konsisten di ReadingHistoryActivity dan BookshelfFragment.

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.databinding.ItemLoanBinding
import com.example.perpustakaan2.util.Constants
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class PlusReadingEntry(
    val bookId: String,
    val title: String,
    val coverUrl: String,
    val author: String,
    val page: Int,
    val totalPages: Int,
    val updatedAt: Long
)

sealed class HistoryEntry {
    abstract val sortTime: Long
    abstract val stableId: String

    data class LoanEntry(val loan: Loan) : HistoryEntry() {
        override val sortTime: Long
            get() = maxOf(loan.terakhirDibaca, loan.tanggalPinjam)
        override val stableId: String
            get() = "loan:${loan.id}"
    }

    data class PlusEntry(val entry: PlusReadingEntry) : HistoryEntry() {
        override val sortTime: Long
            get() = entry.updatedAt
        override val stableId: String
            get() = "plus:${entry.bookId}"
    }
}

class ReadingHistoryAdapter(
    private val onReadLoanClick: (Loan) -> Unit = {},
    private val onReturnLoanClick: (Loan) -> Unit = {},
    private val onReadPlusClick: (PlusReadingEntry) -> Unit = {},
    private val onOpenBookDetailClick: (String) -> Unit = {}
) : ListAdapter<HistoryEntry, ReadingHistoryAdapter.HistoryViewHolder>(DiffCallback()) {

    private val idLocale = Locale.forLanguageTag("id-ID")
    private val jakartaTz = TimeZone.getTimeZone("Asia/Jakarta")

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HistoryViewHolder {
        val binding = ItemLoanBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return HistoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HistoryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class HistoryViewHolder(private val binding: ItemLoanBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: HistoryEntry) {
            when (item) {
                is HistoryEntry.LoanEntry -> bindLoan(item.loan)
                is HistoryEntry.PlusEntry -> bindPlus(item.entry)
            }
        }

        private fun bindLoan(loan: Loan) {
            val ctx = binding.root.context
            val dateFormat = SimpleDateFormat("dd MMM yyyy", idLocale).apply { timeZone = jakartaTz }
            val isStillActive = loan.status == Constants.STATUS_AKTIF ||
                loan.status == Constants.STATUS_DIPERPANJANG

            binding.tvLoanTitle.text = loan.judulBuku
            binding.tvLoanStatus.setBackgroundResource(
                if (loan.status == Constants.STATUS_BUKU_DIHAPUS) R.drawable.bg_badge_error else R.drawable.bg_badge_primary
            )
            binding.tvLoanStatus.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (loan.status == Constants.STATUS_BUKU_DIHAPUS) R.color.error else R.color.primary
                )
            )
            binding.tvLoanStatus.text = if (loan.status == Constants.STATUS_BUKU_DIHAPUS) {
                "STATUS: BUKU DIHAPUS ADMIN"
            } else {
                "STATUS: ${loan.status.uppercase(idLocale)}"
            }
            binding.tvLoanDueDate.text = "Dipinjam: ${dateFormat.format(Date(loan.tanggalPinjam))} (${loan.tipe.uppercase(idLocale)})"
            binding.tvReadingProgress.text = "Terakhir dibaca: Hal ${loan.halamanTerakhir}"
            binding.btnExtendLoan.visibility = View.GONE

            if (isStillActive) {
                binding.btnReadLoan.visibility = View.VISIBLE
                binding.btnReadLoan.text = "Lanjut Baca"
                binding.btnReturnLoan.visibility = View.VISIBLE
                binding.btnReturnLoan.text = if (loan.tipe == Constants.TIPE_KILAT) "Akhiri Sesi" else "Kembalikan"
                binding.btnReturnLoan.setTextColor(ContextCompat.getColor(ctx, R.color.error))
                binding.btnReturnLoan.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.error))
                binding.btnReturnLoan.setOnClickListener { onReturnLoanClick(loan) }
            } else {
                binding.btnReadLoan.visibility = View.GONE
                if (loan.status != Constants.STATUS_BUKU_DIHAPUS && loan.bookId.isNotBlank()) {
                    binding.btnReturnLoan.visibility = View.VISIBLE
                    binding.btnReturnLoan.text = "Detail & Ulas"
                    binding.btnReturnLoan.setTextColor(ContextCompat.getColor(ctx, R.color.primary))
                    binding.btnReturnLoan.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.outline))
                    binding.btnReturnLoan.setOnClickListener { onOpenBookDetailClick(loan.bookId) }
                } else {
                    binding.btnReturnLoan.visibility = View.GONE
                }
            }

            if (loan.urlSampul.isNotEmpty()) {
                binding.ivLoanCover.load(loan.urlSampul) {
                    crossfade(true)
                    placeholder(R.drawable.ic_book)
                    error(R.drawable.ic_book)
                }
            } else {
                binding.ivLoanCover.setImageResource(R.drawable.ic_book)
            }

            binding.btnReadLoan.setOnClickListener { onReadLoanClick(loan) }
            binding.root.setOnClickListener {
                if (loan.status != Constants.STATUS_BUKU_DIHAPUS && loan.bookId.isNotBlank()) {
                    onOpenBookDetailClick(loan.bookId)
                }
            }
        }

        private fun bindPlus(entry: PlusReadingEntry) {
            val ctx = binding.root.context
            val dateTimeFormat = SimpleDateFormat("dd MMM yyyy, HH:mm", idLocale).apply { timeZone = jakartaTz }

            binding.tvLoanTitle.text = entry.title.ifBlank { "Buku" }
            binding.tvLoanStatus.setBackgroundResource(R.drawable.bg_badge_gold)
            binding.tvLoanStatus.setTextColor(ContextCompat.getColor(ctx, R.color.primary_dark))
            binding.tvLoanStatus.text = "E-PUSTAKA PLUS"

            val timeText = if (entry.updatedAt > 0L) "${dateTimeFormat.format(Date(entry.updatedAt))} WIB" else "-"
            binding.tvLoanDueDate.text = if (entry.author.isNotBlank()) {
                "${entry.author} · $timeText"
            } else {
                "Terakhir dibaca: $timeText"
            }
            binding.tvReadingProgress.text = if (entry.totalPages > 0) {
                "Progres: Halaman ${entry.page} dari ${entry.totalPages}"
            } else {
                "Terakhir dibaca: Halaman ${entry.page}"
            }

            binding.btnExtendLoan.visibility = View.GONE
            binding.btnReadLoan.visibility = View.VISIBLE
            binding.btnReadLoan.text = "Lanjut Baca (Hal ${entry.page})"
            binding.btnReturnLoan.visibility = View.VISIBLE
            binding.btnReturnLoan.text = "Detail & Ulas"
            binding.btnReturnLoan.setTextColor(ContextCompat.getColor(ctx, R.color.primary))
            binding.btnReturnLoan.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.outline))

            if (entry.coverUrl.isNotBlank()) {
                binding.ivLoanCover.load(entry.coverUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_book)
                    error(R.drawable.ic_book)
                }
            } else {
                binding.ivLoanCover.setImageResource(R.drawable.ic_book)
            }

            binding.btnReadLoan.setOnClickListener { onReadPlusClick(entry) }
            binding.btnReturnLoan.setOnClickListener { onOpenBookDetailClick(entry.bookId) }
            binding.root.setOnClickListener { onOpenBookDetailClick(entry.bookId) }
        }
    }

    private class DiffCallback : DiffUtil.ItemCallback<HistoryEntry>() {
        override fun areItemsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry): Boolean =
            oldItem == newItem
    }
}
