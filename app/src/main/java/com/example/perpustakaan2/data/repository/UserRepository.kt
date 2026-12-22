package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.data.model.User
import com.example.perpustakaan2.util.Constants
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/**
 * Ambil daftar seluruh pengguna secara realtime dan ubah role akun dari sisi admin.
 * Terhubung ke koleksi Firestore `users`.
 * Dipakai di AdminDashboardActivity, AdminLoansActivity, dan UserListActivity.
 */
class UserRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    private val usersCollection = firestore.collection(Constants.COLLECTION_USERS)

    // Pantau seluruh dokumen pengguna diurutkan dari tanggal daftar terbaru.
    fun getAllUsersFlow(): Flow<List<User>> = callbackFlow {
        val listener = usersCollection.addSnapshotListener { snapshot, error ->
            if (error != null) {
                trySend(emptyList())
                return@addSnapshotListener
            }
            val list = snapshot?.documents?.mapNotNull { doc ->
                User.fromSnapshot(doc)
            } ?: emptyList()
            trySend(list.sortedByDescending { it.tanggalDaftar })
        }
        awaitClose { listener.remove() }
    }

    // Perbarui field role (member atau admin) pada dokumen pengguna tertentu.
    suspend fun updateUserRole(userId: String, newRole: String): Result<Unit> {
        return try {
            if (EpustakaApi.protectedBuild) {
                EpustakaApi().post("/admin/users/role", org.json.JSONObject().put("uid", userId).put("role", newRole))
            } else {
                usersCollection.document(userId).update("role", newRole).await()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
