package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.util.UserMessage
import com.example.perpustakaan2.data.model.User
import com.example.perpustakaan2.util.Constants
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * Urus autentikasi akun (daftar, login, reset sandi, ganti sandi admin) dan data profil dasar.
 * Terhubung ke Firebase Auth serta koleksi Firestore `users` dan `reviews`.
 * Dipakai di SplashActivity, LoginActivity, RegisterActivity, MainActivity, AdminDashboardActivity, dan ProfileFragment.
 */
class AuthRepository(
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    val currentUser: FirebaseUser?
        get() = auth.currentUser

    // Buat akun baru di Firebase Auth, kirim email verifikasi, lalu simpan profil member awal di Firestore.
    suspend fun register(nama: String, email: String, pass: String): Result<String> {
        return try {
            val authResult = auth.createUserWithEmailAndPassword(email, pass).await()
            val firebaseUser = authResult.user ?: throw UserMessage("Pendaftaran akun gagal dibuat.")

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

            firebaseUser.sendEmailVerification().await()
            Result.success("Pendaftaran berhasil! Silakan periksa inbox/spam email $email untuk mengklik link verifikasi sebelum login.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            auth.signOut()
        }
    }

    suspend fun hasCurrentAdminSession(): Boolean = currentAdminStatus() == true

    // Cek status admin: pada build protected baca custom claim token, di mode dev cukup cocokkan email admin.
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

    // Wajib re-autentikasi dulu dengan sandi lama sebelum mengganti kata sandi akun admin.
    suspend fun changeAdminPassword(currentPassword: String, newPassword: String) {
        val user = auth.currentUser ?: throw UserMessage("Silakan masuk kembali sebagai admin.")
        val email = user.email ?: throw UserMessage("Akun ini tidak memakai kata sandi.")
        if (!EpustakaApi.protectedBuild || !hasCurrentAdminSession() || auth.currentUser?.uid != user.uid) {
            throw UserMessage("Silakan masuk kembali sebagai admin.")
        }
        user.reauthenticate(EmailAuthProvider.getCredential(email, currentPassword)).await()
        user.updatePassword(newPassword).await()
    }

    // Masuk dengan email dan sandi, cek verifikasi email non-admin, lalu sinkronkan role dari token atau Firestore.
    suspend fun login(email: String, pass: String): Result<User> {
        val isAdminAccount = !EpustakaApi.protectedBuild && email.equals("admin@epustaka.com", ignoreCase = true)

        return try {
            val authResult = auth.signInWithEmailAndPassword(email, pass).await()
            val firebaseUser = authResult.user ?: throw UserMessage("Pengguna tidak ditemukan.")

            try {
                firebaseUser.reload().await()
            } catch (_: Exception) {}

            // Tolak login member yang belum verifikasi email dan kirim ulang tautan verifikasinya.
            val adminClaim = EpustakaApi.protectedBuild && firebaseUser.getIdToken(false).await().claims["admin"] == true
            if (!isAdminAccount && !adminClaim && !firebaseUser.isEmailVerified) {
                try {
                    firebaseUser.sendEmailVerification()
                } catch (_: Exception) {}
                auth.signOut()
                throw UserMessage("Verifikasi email sebelum masuk. Periksa kotak masuk atau folder spam.")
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

            // Pada build protected, role selalu ikut claim server agar tidak bisa diubah dari dokumen user.
            if (EpustakaApi.protectedBuild) {
                user = user.copy(role = if (adminClaim) Constants.ROLE_ADMIN else Constants.ROLE_MEMBER)
            } else if (isAdminAccount && !user.role.equals(Constants.ROLE_ADMIN, ignoreCase = true)) {
                user = user.copy(role = Constants.ROLE_ADMIN, nama = "Pustakawan Admin")
            }

            Result.success(user)
        } catch (e: CancellationException) {
            auth.signOut()
            throw e
        } catch (e: Exception) {
            auth.signOut()
            Result.failure(e)
        }
    }

    // Kirim tautan reset kata sandi; pada build protected pakai pesan netral agar tidak membocorkan status email.
    suspend fun sendPasswordReset(email: String): Result<String> {
        if (EpustakaApi.protectedBuild) return try {
            auth.sendPasswordResetEmail(email.trim()).await()
            Result.success("Jika email terdaftar, tautan reset akan dikirim.")
        } catch (error: com.google.firebase.auth.FirebaseAuthInvalidUserException) {
            Result.success("Jika email terdaftar, tautan reset akan dikirim.")
        } catch (error: Exception) {
            Result.failure(error)
        }
        val trimmedEmail = email.trim()
        if (trimmedEmail.isEmpty()) {
            return Result.failure(UserMessage("Alamat email tidak boleh kosong."))
        }
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(trimmedEmail).matches()) {
            return Result.failure(UserMessage("Periksa kembali alamat email."))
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
                return Result.failure(UserMessage("Email belum terdaftar."))
            }

            // 3. Kirim link reset password ke email pengguna
            auth.sendPasswordResetEmail(trimmedEmail).await()
            Result.success("Tautan untuk mengubah kata sandi telah dikirim ke $trimmedEmail. Silakan periksa inbox atau folder spam Gmail Anda.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Kirim ulang email verifikasi untuk pengguna yang sedang aktif.
    suspend fun resendVerificationEmail(): Result<String> {
        return try {
            val user = auth.currentUser ?: throw UserMessage("Silakan masuk kembali.")
            user.sendEmailVerification().await()
            Result.success("Email verifikasi telah dikirim ulang ke ${user.email}.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Ambil profil pengguna dari Firestore, termasuk fallback akun admin dan sinkronisasi role.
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
            } else throw UserMessage("Data profil tidak ditemukan.")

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
            Result.failure(e)
        }
    }

    // Perbarui nama profil lalu ikut sinkronkan nama pengguna pada ulasan lamanya.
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
            Result.failure(e)
        }
    }

    // Perbarui URL foto profil dan sinkronkan juga ke seluruh ulasan milik pengguna.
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
            Result.failure(e)
        }
    }

    // Akhiri sesi login Firebase Auth saat ini.
    fun logout() {
        auth.signOut()
    }
}
