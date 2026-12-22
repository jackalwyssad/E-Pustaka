package com.example.perpustakaan2

import com.example.perpustakaan2.adapter.HistoryEntry
import com.example.perpustakaan2.adapter.PlusReadingEntry
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.data.model.CatalogBook
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.catalogBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogBookTest {
    private val book = Book(id = "j", judul = "J")
    private val plus = PlusReadingEntry("j", "J", "cover", "author", 4, 7, 123L)

    @Test fun stockDisplaysActiveCapacityWithReservedSlots() {
        val original = book.copy(stokAwal = 1, stokMaksimal = 3, stokTersedia = 0)
        assertEquals(1, original.totalStock)
        val reserved = original.copy(stokTambahan = 1)
        assertEquals(2, reserved.totalStock)
        assertEquals(0, reserved.availableStock)
        assertEquals(2, reserved.copy(stokTersedia = 2).totalStock)
    }

    @Test fun savedMetadataDoesNotAuthorizeReadingOrReviewing() {
        assertEquals(CatalogBook.Checking, HistoryEntry.PlusEntry(plus).initialState)
        assertEquals(CatalogBook.Checking, HistoryEntry.LoanEntry(Loan(bookId = "j", status = "dikembalikan")).initialState)
        assertEquals(CatalogBook.Missing, HistoryEntry.LoanEntry(Loan(bookId = "j", status = "buku_dihapus")).initialState)
        assertEquals(CatalogBook.Unverified, HistoryEntry.PlusEntry(plus.copy(bookId = "")).initialState)
    }

    @Test fun deletingBookDisablesBothPlusAndReturnedLoanActions() {
        val rows = listOf(HistoryEntry.PlusEntry(plus), HistoryEntry.LoanEntry(
            Loan(bookId = "j", status = "dikembalikan")
        ))
        for (row in rows) {
            assertFalse(row.canOpen(CatalogBook.Checking))
            assertFalse(row.canOpen(CatalogBook.Unverified))
            assertTrue(row.canOpen(CatalogBook.Available(book)))
            assertFalse(row.canOpen(CatalogBook.Missing))
            assertFalse(row.canOpen(CatalogBook.Available(book.copy(id = "another"))))
        }
        val deleted = HistoryEntry.LoanEntry(Loan(bookId = "j", status = "buku_dihapus"))
        assertFalse(deleted.canOpen(CatalogBook.Available(book)))
    }

    @Test fun onlyConfirmedCatalogDataOpensDetails() {
        assertEquals(CatalogBook.Checking, catalogBook(book, fromCache = true))
        assertEquals(CatalogBook.Checking, catalogBook(null, fromCache = true))
        assertEquals(CatalogBook.Available(book), catalogBook(book, fromCache = false))
        assertEquals(CatalogBook.Missing, catalogBook(null, fromCache = false))
    }
}
