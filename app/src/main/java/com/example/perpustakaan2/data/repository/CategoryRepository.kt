package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.data.model.Category
import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.DummyData
import com.example.perpustakaan2.util.UserMessage
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/**
 * Kelola data kategori buku beserta validasi nama agar tidak kosong atau duplikat.
 * Terhubung ke koleksi Firestore `categories` dengan fallback `DummyData.sampleCategories`.
 * Dipakai di HomeFragment, SearchFragment, AddEditBookActivity, AdminDashboardActivity, dan ManageCategoriesActivity.
 */
class CategoryRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    private val categoriesCollection = firestore.collection(Constants.COLLECTION_CATEGORIES)

    // Pantau daftar kategori secara realtime; gunakan data contoh jika Firestore kosong atau error.
    fun getCategoriesFlow(): Flow<List<Category>> = callbackFlow {
        val listener = categoriesCollection.addSnapshotListener { snapshot, error ->
            if (error != null) {
                trySend(DummyData.sampleCategories)
                return@addSnapshotListener
            }
            val list = snapshot?.documents?.mapNotNull { doc ->
                Category.fromSnapshot(doc)
            } ?: emptyList()

            if (list.isEmpty()) {
                trySend(DummyData.sampleCategories)
            } else {
                trySend(list)
            }
        }
        awaitClose { listener.remove() }
    }

    // Rapikan nama kategori, tolak jika kosong atau sudah ada, lalu simpan ke Firestore.
    suspend fun addCategory(category: Category): Result<String> {
        return try {
            val cleanName = cleanCategoryName(category.namaKategori)
            if (cleanName.isEmpty()) {
                return Result.failure(UserMessage("Nama kategori tidak boleh kosong."))
            }
            val existing = categoriesCollection.get().await().documents.mapNotNull { Category.fromSnapshot(it) }
            if (isDuplicateName(cleanName, existing)) {
                return Result.failure(UserMessage("Kategori \"$cleanName\" sudah ada."))
            }
            val docRef = if (category.id.isNotBlank()) categoriesCollection.document(category.id) else categoriesCollection.document()
            val newCategory = category.copy(id = docRef.id, namaKategori = cleanName)
            docRef.set(newCategory).await()
            Result.success(docRef.id)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Validasi nama baru dengan mengecualikan ID kategori sendiri sebelum memperbarui dokumen.
    suspend fun updateCategory(category: Category): Result<Unit> {
        return try {
            val cleanName = cleanCategoryName(category.namaKategori)
            if (cleanName.isEmpty()) {
                return Result.failure(UserMessage("Nama kategori tidak boleh kosong."))
            }
            val existing = categoriesCollection.get().await().documents.mapNotNull { Category.fromSnapshot(it) }
            if (isDuplicateName(cleanName, existing, excludeId = category.id)) {
                return Result.failure(UserMessage("Kategori \"$cleanName\" sudah ada."))
            }
            categoriesCollection.document(category.id).set(category.copy(namaKategori = cleanName)).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Helper normalisasi spasi/huruf dan cek duplikasi nama kategori (ikut diuji di CategoryValidationTest).
    companion object {
        fun cleanCategoryName(name: String): String =
            name.trim().replace(Regex("\\s+"), " ")

        fun normalizeName(name: String): String =
            cleanCategoryName(name).lowercase()

        fun isDuplicateName(
            candidateName: String,
            existingCategories: List<Category>,
            excludeId: String? = null
        ): Boolean {
            val target = normalizeName(candidateName)
            if (target.isEmpty()) return false
            return existingCategories.any { cat ->
                cat.id != excludeId && normalizeName(cat.namaKategori) == target
            }
        }
    }

    // Hapus dokumen kategori dari Firestore berdasarkan ID.
    suspend fun deleteCategory(categoryId: String): Result<Unit> {
        return try {
            categoriesCollection.document(categoryId).delete().await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
