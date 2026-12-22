package com.example.perpustakaan2.adapter

// Adapter RecyclerView untuk menampilkan daftar buku di panel admin.
// Dipakai di AdminDashboardActivity dengan layout item_admin_book dan model Book.
// Setiap baris punya tombol aksi edit serta hapus buku lewat callback.

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.databinding.ItemAdminBookBinding

class AdminBookAdapter(
    private val onEditClick: (Book) -> Unit,
    private val onDeleteClick: (Book) -> Unit,
) : ListAdapter<Book, AdminBookAdapter.AdminBookViewHolder>(DiffCallback) {

    inner class AdminBookViewHolder(private val binding: ItemAdminBookBinding) :
        RecyclerView.ViewHolder(binding.root) {

        // Mengisi info buku, ringkasan stok/antrian, sampul, dan tombol aksi admin.
        fun bind(book: Book) {
            binding.tvAdminBookTitle.text = if (book.draft) "Draf · ${book.title}" else book.title
            binding.tvAdminBookAuthor.text = book.author
            binding.tvAdminBookCategory.text = book.category.ifBlank { "Umum" }
            binding.tvAdminBookStock.text = binding.root.context.getString(
                R.string.stock_admin, book.availableStock, book.totalStock, book.quickReadSlots, book.queueCount
            )

            // Muat gambar sampul dari URL, pakai ikon bawaan kalau kosong atau gagal.
            if (book.coverUrl.isNotBlank()) {
                binding.ivAdminBookCover.load(book.coverUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_book)
                    error(R.drawable.ic_book)
                }
            } else {
                binding.ivAdminBookCover.setImageResource(R.drawable.ic_book)
            }

            // Teruskan klik edit dan hapus ke halaman pemanggil.
            binding.btnEditBook.setOnClickListener { onEditClick(book) }
            binding.btnDeleteBook.setOnClickListener { onDeleteClick(book) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AdminBookViewHolder {
        val binding = ItemAdminBookBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AdminBookViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AdminBookViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    companion object DiffCallback : DiffUtil.ItemCallback<Book>() {
        override fun areItemsTheSame(oldItem: Book, newItem: Book) =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: Book, newItem: Book) =
            oldItem == newItem
    }
}
