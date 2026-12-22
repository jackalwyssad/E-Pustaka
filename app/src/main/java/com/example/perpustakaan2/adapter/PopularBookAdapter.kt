package com.example.perpustakaan2.adapter

// Adapter daftar buku populer yang digulir menyamping di halaman beranda.
// Dipakai di HomeFragment dengan layout item_popular_book dan model Book.

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.databinding.ItemPopularBookBinding

class PopularBookAdapter(
    private val onBookClick: (Book) -> Unit
) : ListAdapter<Book, PopularBookAdapter.PopularViewHolder>(BookDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PopularViewHolder {
        val binding = ItemPopularBookBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PopularViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PopularViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PopularViewHolder(private val binding: ItemPopularBookBinding) : RecyclerView.ViewHolder(binding.root) {
        // Isi judul, penulis, sampul buku, dan aksi klik kartu ke detail buku.
        fun bind(book: Book) {
            binding.tvPopularTitle.text = book.judul
            binding.tvPopularAuthor.text = book.penulis

            if (book.urlSampul.isNotEmpty()) {
                binding.ivPopularCover.load(book.urlSampul) {
                    crossfade(true)
                }
            } else {
                binding.ivPopularCover.setImageResource(R.drawable.ic_book)
            }

            binding.cardPopular.setOnClickListener { onBookClick(book) }
            binding.btnPopularBorrow.setOnClickListener { onBookClick(book) }
            binding.btnPopularBorrow.setText(if (book.stokTersedia > 0) R.string.open_borrow else R.string.open_details)
        }
    }

    class BookDiffCallback : DiffUtil.ItemCallback<Book>() {
        override fun areItemsTheSame(oldItem: Book, newItem: Book): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Book, newItem: Book): Boolean = oldItem == newItem
    }
}
