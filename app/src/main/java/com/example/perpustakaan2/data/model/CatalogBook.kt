package com.example.perpustakaan2.data.model

// Riwayat tetap disimpan walaupun dokumen katalog sudah tidak ada.
// Cache kosong atau pembacaan gagal belum membuktikan buku telah dihapus.
internal sealed interface CatalogBook {
    object Checking : CatalogBook
    object Missing : CatalogBook
    object Unverified : CatalogBook
    data class Available(val book: Book) : CatalogBook
}

internal fun catalogBook(book: Book?, fromCache: Boolean): CatalogBook = when {
    fromCache -> CatalogBook.Checking
    book == null -> CatalogBook.Missing
    else -> CatalogBook.Available(book)
}
