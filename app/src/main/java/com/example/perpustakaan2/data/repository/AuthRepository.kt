package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.data.model.User
import com.example.perpustakaan2.util.Constants
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

class AuthRepository(
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    val currentUser: FirebaseUser?
        get() = auth.currentUser

    suspend fun register(nama: String, email: String, pass: String): Result<String> {
        return try {
            val authResult = auth.createUserWithEmailAndPassword(email, pass).await()
            val firebaseUser = authResult.user ?: throw Exception("Pendaftaran akun gagal dibuat.")

            // Kirim link verifikasi ke Gmail
            firebaseUser.sendEmailVerification().await()

            // Simpan profil awal di Firestore
            val user = User(
                id = firebaseUser.uid,
                nama = nama,
                email = email,
                role = Constants.ROLE_MEMBER,
                tanggalDaftar = System.currentTimeMillis()
            )
            firestore.collection(Constants.COLLECTION_USERS)
                .document(firebaseUser.uid)
                .set(user)
                .await()

            Result.success("Pendaftaran berhasil! Silakan periksa inbox/spam email $email untuk mengklik link verifikasi sebelum login.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun hasCurrentAdminSession(): Boolean = currentAdminStatus() == true

    suspend fun currentAdminStatus(): Boolean? {
        val user = auth.currentUser ?: return null
        if (!EpustakaApi.protectedBuild) return user.email.equals("admin@epustaka.com", ignoreCase = true)
        return try {
            user.getIdToken(false).await().claims["admin"] == true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    suspend fun changeAdminPassword(currentPassword: String, newPassword: String) {
        val user = auth.currentUser ?: error("Masuk kembali sebagai admin.")
        val email = user.email ?: error("Akun ini tidak memiliki sandi email.")
        check(EpustakaApi.protectedBuild && hasCurrentAdminSession() && auth.currentUser?.uid == user.uid) {
            "Masuk kembali sebagai admin."
        }
        user.reauthenticate(EmailAuthProvider.getCredential(email, currentPassword)).await()
        user.updatePassword(newPassword).await()
    }

    suspend fun login(email: String, pass: String): Result<User> {
        val isAdminAccount = !EpustakaApi.protectedBuild && email.equals("admin@epustaka.com", ignoreCase = true)

        return try {
            val authResult = auth.signInWithEmailAndPassword(email, pass).await()
            val firebaseUser = authResult.user ?: throw Exception("Pengguna tidak ditemukan.")

            try {
                firebaseUser.reload().await()
            } catch (_: Exception) {}

            val adminClaim = EpustakaApi.protectedBuild && firebaseUser.getIdToken(false).await().claims["admin"] == true
            if (!isAdminAccount && !adminClaim && !firebaseUser.isEmailVerified) {
                try {
                    firebaseUser.sendEmailVerification()
                } catch (_: Exception) {}
                auth.signOut()
                throw Exception("Email Anda belum diverifikasi. Silakan buka Gmail Anda dan klik tautan verifikasi yang telah dikirimkan.")
            }

            val doc = firestore.collection(Constants.COLLECTION_USERS)
                .document(firebaseUser.uid)
                .get()
                .await()

            var user = if (doc.exists()) {
                User.fromSnapshot(doc)
            } else {
                User(
                    id = firebaseUser.uid,
                    nama = if (isAdminAccount) "Pustakawan Admin" else (firebaseUser.displayName ?: "Pengguna"),
                    email = email,
                    role = if (isAdminAccount) Constants.ROLE_ADMIN else Constants.ROLE_MEMBER
                )
            }

            if (EpustakaApi.protectedBuild) {
                user = user.copy(role = if (adminClaim) Constants.ROLE_ADMIN else Constants.ROLE_MEMBER)
            } else if (isAdminAccount && !user.role.equals(Constants.ROLE_ADMIN, ignoreCase = true)) {
                user = user.copy(role = Constants.ROLE_ADMIN, nama = "Pustakawan Admin")
            }

            Result.success(user)
        } catch (e: Exception) {
            Result.failure(Exception(Constants.translateError(e)))
        }
    }

    suspend fun sendPasswordReset(email: String): Result<String> {
        if (EpustakaApi.protectedBuild) return try {
            auth.sendPasswordResetEmail(email.trim()).await()
            Result.success("Jika email terdaftar, tautan reset akan dikirim.")
        } catch (error: com.google.firebase.auth.FirebaseAuthInvalidUserException) {
            Result.success("Jika email terdaftar, tautan reset akan dikirim.")
        } catch (error: Exception) {
            Result.failure(Exception(Constants.translateError(error)))
        }
        val trimmedEmail = email.trim()
        if (trimmedEmail.isEmpty()) {
            return Result.failure(Exception("Alamat email tidak boleh kosong."))
        }
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(trimmedEmail).matches()) {
            return Result.failure(Exception("Format email tidak valid. Masukkan alamat email yang benar."))
        }

        return try {
            // 1. Cek apakah email terdaftar di Firestore collection "users"
            val firestoreDocs = firestore.collection(Constants.COLLECTION_USERS)
                .whereEqualTo("email", trimmedEmail)
                .get()
                .await()

            val firestoreDocsLower = if (firestoreDocs.isEmpty) {
                firestore.collection(Constants.COLLECTION_USERS)
                    .whereEqualTo("email", trimmedEmail.lowercase())
                    .get()
                    .await()
            } else {
                firestoreDocs
            }

            // 2. Cek metode login di Firebase Auth
            val signInMethods = try {
                auth.fetchSignInMethodsForEmail(trimmedEmail).await().signInMethods
            } catch (_: Exception) {
                null
            }

            val isAdmin = trimmedEmail.equals("admin@epustaka.com", ignoreCase = true)
            val isRegistered = !firestoreDocsLower.isEmpty || !signInMethods.isNullOrEmpty() || isAdmin

            if (!isRegistered) {
                return Result.failure(Exception("Email belum terdaftar. Silakan daftar akun baru terlebih dahulu."))
            }

            // 3. Kirim link reset password ke email pengguna
            auth.sendPasswordResetEmail(trimmedEmail).await()
            Result.success("Tautan untuk mengubah kata sandi telah dikirim ke $trimmedEmail. Silakan periksa inbox atau folder spam Gmail Anda.")
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: e.message ?: ""
            val friendlyMsg = when {
                msg.contains("no user record", ignoreCase = true) ||
                msg.contains("user-not-found", ignoreCase = true) ||
                msg.contains("belum terdaftar", ignoreCase = true) ->
                    "Email belum terdaftar. Silakan daftar akun baru terlebih dahulu."
                msg.contains("badly formatted", ignoreCase = true) ||
                msg.contains("invalid-email", ignoreCase = true) ->
                    "Format email tidak valid. Pastikan alamat email sudah benar."
                msg.contains("network error", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ->
                    "Gagal terhubung ke internet. Periksa koneksi data atau Wi-Fi Anda."
                else -> msg
            }
            Result.failure(Exception(friendlyMsg))
        }
    }

    suspend fun resendVerificationEmail(): Result<String> {
        return try {
            val user = auth.currentUser ?: throw Exception("Pengguna belum login.")
            user.sendEmailVerification().await()
            Result.success("Email verifikasi telah dikirim ulang ke ${user.email}.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getUserProfile(userId: String): Result<User> {
        val current = auth.currentUser
        val isMasterAdmin = !EpustakaApi.protectedBuild && (userId == "admin_master_epustaka" ||
                (current != null && current.email.equals("admin@epustaka.com", ignoreCase = true)))

        if (isMasterAdmin) {
            val adminUser = User(
                id = userId,
                nama = "Pustakawan Admin",
                email = "admin@epustaka.com",
                role = Constants.ROLE_ADMIN
            )
            try {
                firestore.collection(Constants.COLLECTION_USERS).document(userId).set(adminUser)
            } catch (_: Exception) {}
            return Result.success(adminUser)
        }

        return try {
            val doc = firestore.collection(Constants.COLLECTION_USERS).document(userId).get().await()
            val user = if (doc.exists()) User.fromSnapshot(doc) else if (current?.uid == userId) {
                User(id = userId, nama = current.displayName.orEmpty(), email = current.email.orEmpty())
            } else throw Exception("Data profil tidak ditemukan.")

            val finalUser = if (EpustakaApi.protectedBuild && current?.uid == userId) {
                val admin = current.getIdToken(false).await().claims["admin"] == true
                user.copy(role = if (admin) Constants.ROLE_ADMIN else Constants.ROLE_MEMBER)
            } else if (user.email.equals("admin@epustaka.com", ignoreCase = true)) {
                user.copy(role = Constants.ROLE_ADMIN, nama = "Pustakawan Admin")
            } else {
                user
            }

            Result.success(finalUser)
        } catch (e: Exception) {
            Result.failure(Exception(Constants.translateError(e)))
        }
    }

    suspend fun updateProfileName(userId: String, newName: String): Result<Unit> {
        return try {
            if (userId != "admin_master_epustaka") {
                firestore.collection(Constants.COLLECTION_USERS).document(userId)
                    .update("nama", newName).await()
            }

            try {
                val userReviews = firestore.collection(Constants.COLLECTION_REVIEWS)
                    .whereEqualTo("userId", userId)
                    .get()
                    .await()
                for (doc in userReviews.documents) {
                    doc.reference.update("namaUser", newName).await()
                }
            } catch (_: Exception) {}

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(Exception("Gagal memperbarui nama profil: ${Constants.translateError(e)}"))
        }
    }

    suspend fun updateProfilePhoto(userId: String, photoUrl: String): Result<Unit> {
        return try {
            if (userId != "admin_master_epustaka") {
                firestore.collection(Constants.COLLECTION_USERS).document(userId)
                    .update("fotoProfil", photoUrl).await()
            }

            try {
                val userReviews = firestore.collection(Constants.COLLECTION_REVIEWS)
                    .whereEqualTo("userId", userId)
                    .get()
                    .await()
                for (doc in userReviews.documents) {
                    doc.reference.update("fotoProfil", photoUrl).await()
                }
            } catch (_: Exception) {}

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(Exception("Gagal memperbarui foto profil: ${Constants.translateError(e)}"))
        }
    }

    fun logout() {
        auth.signOut()
    }
}
