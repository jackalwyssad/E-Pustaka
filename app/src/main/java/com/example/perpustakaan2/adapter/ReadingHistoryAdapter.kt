package com.example.perpustakaan2.adapter

// Adapter gabungan untuk menampilkan riwayat peminjaman (reguler/kilat) dan riwayat baca E-Pustaka Plus.
// Memakai layout item_loan agar tampilan kartu konsisten di ReadingHistoryActivity dan BookshelfFragment.

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.CatalogBook
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.repository.BookRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
    val bookId: String get() = when (this) {
        is LoanEntry -> loan.bookId
        is PlusEntry -> entry.bookId
    }

    internal val initialState: CatalogBook get() = when {
        this is LoanEntry && loan.status == Constants.STATUS_BUKU_DIHAPUS -> CatalogBook.Missing
        bookId.isBlank() || '/' in bookId -> CatalogBook.Unverified
        else -> CatalogBook.Checking
    }

    internal fun canOpen(state: CatalogBook): Boolean =
        initialState == CatalogBook.Checking && state is CatalogBook.Available && state.book.id == bookId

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

    private val books = BookRepository()
    private val idLocale = Locale.forLanguageTag("id-ID")
    private val jakartaTz = TimeZone.getTimeZone("Asia/Jakarta")

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HistoryViewHolder {
        val binding = ItemLoanBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return HistoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HistoryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewAttachedToWindow(holder: HistoryViewHolder) = holder.watch()
    override fun onViewDetachedFromWindow(holder: HistoryViewHolder) = holder.stopWatching()
    override fun onViewRecycled(holder: HistoryViewHolder) = holder.stopWatching()

    inner class HistoryViewHolder(private val binding: ItemLoanBinding) : RecyclerView.ViewHolder(binding.root) {
        private lateinit var item: HistoryEntry
        private var watcher: Job? = null

        fun bind(item: HistoryEntry) {
            stopWatching()
            this.item = item
            when (item) {
                is HistoryEntry.LoanEntry -> bindLoan(item.loan)
                is HistoryEntry.PlusEntry -> bindPlus(item.entry)
            }
            renderActions(item.initialState)
            if (itemView.isAttachedToWindow) watch()
        }

        // Hanya pantau kartu yang terlihat, termasuk saat buku dihapus ketika riwayat terbuka.
        fun watch() {
            if (watcher != null || item.initialState != CatalogBook.Checking) return
            val owner = itemView.findViewTreeLifecycleOwner() ?: return
            val bookId = item.bookId
            watcher = owner.lifecycleScope.launch {
                owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    renderActions(CatalogBook.Checking)
                    books.watchCatalogBook(bookId).collect { renderActions(it) }
                }
            }
        }

        fun stopWatching() {
            watcher?.cancel()
            watcher = null
        }

        private fun renderActions(state: CatalogBook) {
            val ctx = itemView.context
            val plus = item is HistoryEntry.PlusEntry
            val available = item.canOpen(state)
            val missing = state == CatalogBook.Missing
            binding.tvLoanStatus.setBackgroundResource(when {
                missing -> R.drawable.bg_badge_error
                plus -> R.drawable.bg_badge_gold
                else -> R.drawable.bg_badge_primary
            })
            binding.tvLoanStatus.setTextColor(ContextCompat.getColor(ctx, when {
                missing -> R.color.error
                plus -> R.color.primary_dark
                else -> R.color.primary
            }))
            binding.tvLoanStatus.text = when (state) {
                CatalogBook.Missing -> if (plus) "PLUS · BUKU DIHAPUS ADMIN" else "STATUS: BUKU DIHAPUS ADMIN"
                CatalogBook.Checking -> "MEMERIKSA KATALOG"
                CatalogBook.Unverified -> "KATALOG BELUM TERSEDIA"
                is CatalogBook.Available -> when (val row = item) {
                    is HistoryEntry.PlusEntry -> "E-PUSTAKA PLUS"
                    is HistoryEntry.LoanEntry -> "STATUS: ${row.loan.status.uppercase(idLocale)}"
                }
            }

            val visibility = when {
                available -> View.VISIBLE
                state == CatalogBook.Checking -> View.INVISIBLE
                else -> View.GONE
            }
            binding.loanActions.visibility = visibility
            binding.loanActionDivider.visibility = visibility
            binding.root.setOnClickListener(null)
            binding.root.isClickable = available
            binding.btnReadLoan.setOnClickListener(null)
            binding.btnReturnLoan.setOnClickListener(null)
            if (!available) return

            val bookId = item.bookId
            binding.root.setOnClickListener { onOpenBookDetailClick(bookId) }
            val loan = (item as? HistoryEntry.LoanEntry)?.loan
            val active = loan?.status == Constants.STATUS_AKTIF || loan?.status == Constants.STATUS_DIPERPANJANG
            binding.btnReadLoan.visibility = if (plus || active) View.VISIBLE else View.GONE
            when (val row = item) {
                is HistoryEntry.PlusEntry -> {
                    binding.btnReadLoan.text = "Lanjut Baca (Hal ${row.entry.page})"
                    binding.btnReadLoan.setOnClickListener { onReadPlusClick(row.entry) }
                }
                is HistoryEntry.LoanEntry -> if (active) {
                    binding.btnReadLoan.text = "Lanjut Baca"
                    binding.btnReadLoan.setOnClickListener { onReadLoanClick(row.loan) }
                }
            }
            if (active) {
                binding.btnReturnLoan.text = if (loan.tipe == Constants.TIPE_KILAT) "Akhiri Sesi" else "Kembalikan"
                binding.btnReturnLoan.setOnClickListener { onReturnLoanClick(loan) }
            } else {
                binding.btnReturnLoan.text = "Detail & Ulas"
                binding.btnReturnLoan.setOnClickListener { onOpenBookDetailClick(bookId) }
            }
            binding.btnReturnLoan.setTextColor(ContextCompat.getColor(ctx, if (active) R.color.error else R.color.primary))
            binding.btnReturnLoan.strokeColor = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, if (active) R.color.error else R.color.outline)
            )
        }

        private fun bindLoan(loan: Loan) {
            val dateFormat = SimpleDateFormat("dd MMM yyyy", idLocale).apply { timeZone = jakartaTz }
            binding.tvLoanTitle.text = loan.judulBuku
            binding.tvLoanDueDate.text = "Dipinjam: ${dateFormat.format(Date(loan.tanggalPinjam))} (${loan.tipe.uppercase(idLocale)})"
            binding.tvReadingProgress.text = "Terakhir dibaca: Hal ${loan.halamanTerakhir}"
            binding.btnExtendLoan.visibility = View.GONE

            bindCover(loan.urlSampul)
        }

        private fun bindPlus(entry: PlusReadingEntry) {
            val dateTimeFormat = SimpleDateFormat("dd MMM yyyy, HH:mm", idLocale).apply { timeZone = jakartaTz }

            binding.tvLoanTitle.text = entry.title.ifBlank { "Buku" }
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
            bindCover(entry.coverUrl)
        }

        private fun bindCover(url: String) {
            binding.ivLoanCover.load(url.takeIf { it.isNotBlank() }) {
                crossfade(true)
                placeholder(R.drawable.ic_book)
                error(R.drawable.ic_book)
                fallback(R.drawable.ic_book)
            }
        }
    }

    private class DiffCallback : DiffUtil.ItemCallback<HistoryEntry>() {
        override fun areItemsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry): Boolean =
            oldItem == newItem
    }
}
