package com.example.perpustakaan2

import com.example.perpustakaan2.data.model.Category
import com.example.perpustakaan2.data.repository.CategoryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryValidationTest {
    private val existing = listOf(
        Category(id = "cat-1", namaKategori = "Teknologi"),
        Category(id = "cat-2", namaKategori = "Pengembangan Diri")
    )

    @Test
    fun detectsDuplicateNamesIgnoringCaseAndExtraWhitespace() {
        assertTrue(CategoryRepository.isDuplicateName("Teknologi", existing))
        assertTrue(CategoryRepository.isDuplicateName("teknologi", existing))
        assertTrue(CategoryRepository.isDuplicateName("  TEKNOLOGI  ", existing))
        assertTrue(CategoryRepository.isDuplicateName("pengembangan   diri", existing))
        assertFalse(CategoryRepository.isDuplicateName("Sains", existing))
    }

    @Test
    fun allowsKeepingSameNameWhenEditingSameCategoryId() {
        assertFalse(CategoryRepository.isDuplicateName("teknologi", existing, excludeId = "cat-1"))
        assertTrue(CategoryRepository.isDuplicateName("Teknologi", existing, excludeId = "cat-2"))
    }

    @Test
    fun cleansExtraSpacesInCategoryName() {
        assertEquals("Ilmu Komputer", CategoryRepository.cleanCategoryName("  Ilmu   Komputer "))
    }
}
