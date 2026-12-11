package com.example.perpustakaan2.data.model

// Model data kategori buku untuk dokumen di koleksi Firestore "categories".
// Dipakai oleh CategoryRepository, CategoryChipAdapter, ManageCategoryAdapter,
// HomeFragment, AddEditBookActivity, dan ManageCategoriesActivity.

import com.google.firebase.firestore.DocumentSnapshot

data class Category(
    val id: String = "",
    val namaKategori: String = "",
    val iconEmoji: String = ""
) {
    // Alias berbahasa Inggris untuk properti nama dan ikon kategori.
    val name: String get() = namaKategori
    val icon: String get() = iconEmoji

    companion object {
        // Mapping dokumen Firestore menjadi objek Category.
        fun fromSnapshot(doc: DocumentSnapshot): Category {
            val data = doc.data ?: return Category(id = doc.id)
            return Category(
                id = doc.id,
                namaKategori = data["namaKategori"]?.toString() ?: "",
                iconEmoji = data["iconEmoji"]?.toString() ?: ""
            )
        }
    }
}
