package com.example.perpustakaan2.ui.fragment

import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.UserMessage
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import coil.imageLoader
import coil.load
import coil.request.ImageRequest
import coil.transform.CircleCropTransformation
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.User
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.databinding.FragmentProfileBinding
import com.example.perpustakaan2.ui.AdminDashboardActivity
import com.example.perpustakaan2.ui.FavoritesActivity
import com.example.perpustakaan2.ui.LoginActivity
import com.example.perpustakaan2.ui.ReadingHistoryActivity
import com.example.perpustakaan2.util.CloudUploader
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.example.perpustakaan2.util.LibraryDeviceWorker
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

// Tab Profil di MainActivity: tampilkan info akun, statistik baca, ubah nama/avatar, dan menu fitur pengguna atau admin.
// Memakai layout fragment_profile.xml; terhubung ke AuthRepository, CloudUploader, Firebase Storage, dan LibrarySyncService.
// Membuka FavoritesActivity, ReadingHistoryActivity, PlusActivity, AdminDashboardActivity (khusus admin), dan LoginActivity saat keluar.
class ProfileFragment : Fragment() {

    private var _binding: FragmentProfileBinding? = null
    private val binding get() = _binding!!

    private val authRepository = AuthRepository()
    private var currentUserData: User? = null

    private val pickAvatarLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            try {
                requireContext().contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            handlePickedAvatar(it)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProfileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupListeners()
        authRepository.currentUser?.let {
            binding.layoutStreak.visibility = View.VISIBLE
            observeStreak(it.uid, binding.ivStreak, binding.tvStreakStat, detailed = true)
        }
        observeUserData()
    }

    // Pasang aksi ganti foto profil, ubah nama, navigasi ke menu favorit/riwayat/Plus/admin, dan keluar akun.
    private fun setupListeners() {
        val openGallery = View.OnClickListener {
            if (authRepository.currentUser == null) {
                Toast.makeText(requireContext(), "Silakan masuk akun untuk mengubah foto profil", Toast.LENGTH_SHORT).show()
                return@OnClickListener
            }
            pickAvatarLauncher.launch(arrayOf("image/*"))
        }

        binding.btnChangeAvatar.setOnClickListener(openGallery)
        binding.ivAvatar.setOnClickListener(openGallery)

        binding.btnEditName.setOnClickListener {
            showChangeNameDialog()
        }

        binding.menuFavorites.setOnClickListener {
            startActivity(Intent(requireContext(), FavoritesActivity::class.java))
        }

        binding.menuHistory.setOnClickListener {
            startActivity(Intent(requireContext(), ReadingHistoryActivity::class.java))
        }
        binding.menuPlus.setOnClickListener {
            startActivity(Intent(requireContext(), com.example.perpustakaan2.ui.PlusActivity::class.java))
        }

        binding.menuAdmin.setOnClickListener {
            startActivity(Intent(requireContext(), AdminDashboardActivity::class.java))
        }

        binding.btnLogout.setOnClickListener {
            showLogoutDialog()
        }
    }

    // Muat profil pengguna (atau mode tamu) untuk mengisi nama, email, avatar, badge peran, menu, dan statistik baca.
    private fun observeUserData() {
        binding.menuPlus.visibility = View.GONE
        val fbUser = authRepository.currentUser
        if (fbUser == null) {
            binding.tvProfileName.text = "Tamu"
            binding.tvProfileEmail.text = "Masuk untuk menyimpan riwayat"
            binding.tvRoleBadge.text = "TAMU"
            binding.menuAdmin.visibility = View.GONE
            binding.btnLogout.text = "Masuk / Buat Akun"
            return
        }

        binding.btnLogout.text = "Keluar Akun"

        viewLifecycleOwner.lifecycleScope.launch {
            val res = authRepository.getUserProfile(fbUser.uid)
            res.fold(
                onSuccess = { user ->
                    currentUserData = user
                    val email = user.email.ifBlank { fbUser.email } ?: ""
                    val isAdmin = user.role.equals("admin", ignoreCase = true)
                    val name = if (isAdmin) "Pustakawan Admin" else (user.nama.ifBlank { fbUser.displayName } ?: "Pembaca")
                    val photoUrl = user.fotoProfil?.ifBlank { fbUser.photoUrl?.toString() } ?: ""

                    binding.tvProfileName.text = name
                    binding.tvProfileEmail.text = if (email.isBlank() && isAdmin) "admin@epustaka.com" else email

                    if (photoUrl.isNotBlank()) {
                        binding.ivAvatar.load(photoUrl) {
                            crossfade(true)
                            transformations(CircleCropTransformation())
                            placeholder(R.drawable.ic_person)
                            error(R.drawable.ic_person)
                        }
                    } else {
                        binding.ivAvatar.setImageResource(R.drawable.ic_person)
                    }

                    binding.tvRoleBadge.text = if (isAdmin) "ADMIN" else "MEMBER"
                    binding.tvRoleBadge.setBackgroundResource(
                        if (isAdmin) R.drawable.bg_badge_gold else R.drawable.bg_badge_primary
                    )
                    binding.menuAdmin.visibility = if (isAdmin) View.VISIBLE else View.GONE
                    binding.menuPlus.visibility = if (isAdmin) View.GONE else View.VISIBLE

                    binding.tvPagesRead.text = "${user.totalHalamanDibaca}"
                    binding.tvBooksFinished.text = "${user.totalBukuDibaca} Buku"
                },
                onFailure = {
                    val adminStatus = authRepository.currentAdminStatus()
                    val isAdmin = adminStatus == true

                    binding.tvProfileName.text = if (isAdmin) "Pustakawan Admin" else (fbUser.displayName ?: "Pembaca")
                    binding.tvProfileEmail.text = fbUser.email ?: if (isAdmin) "admin@epustaka.com" else ""
                    binding.tvRoleBadge.text = if (isAdmin) "ADMIN" else "MEMBER"
                    binding.tvRoleBadge.setBackgroundResource(
                        if (isAdmin) R.drawable.bg_badge_gold else R.drawable.bg_badge_primary
                    )
                    binding.menuAdmin.visibility = if (isAdmin) View.VISIBLE else View.GONE
                    binding.menuPlus.visibility = if (adminStatus == false) View.VISIBLE else View.GONE
                }
            )
        }
    }

    // Tampilkan dialog input untuk memperbarui nama profil pengguna.
    private fun showChangeNameDialog() {
        val input = EditText(requireContext()).apply {
            hint = "Nama Lengkap Baru"
            setText(currentUserData?.nama ?: "")
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Ubah Nama Profil")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotBlank()) {
                    val uid = authRepository.currentUser?.uid ?: return@setPositiveButton
                    viewLifecycleOwner.lifecycleScope.launch {
                        val result = authRepository.updateProfileName(uid, newName)
                        result.fold(
                            onSuccess = {
                                Toast.makeText(requireContext(), "Nama berhasil diperbarui", Toast.LENGTH_SHORT).show()
                                observeUserData()
                            },
                            onFailure = { e ->
                                Toast.makeText(requireContext(), Constants.translateError(e, "Nama gagal disimpan. Coba lagi."), Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Kompres foto avatar terpilih, unggah ke CloudUploader (fallback Firebase Storage), lalu simpan URL ke profil.
    private fun handlePickedAvatar(uri: Uri) {
        val uid = authRepository.currentUser?.uid ?: return
        val ctx = context ?: return

        binding.btnChangeAvatar.isEnabled = false
        Toast.makeText(ctx, "Mengunggah foto profil...", Toast.LENGTH_SHORT).show()

        viewLifecycleOwner.lifecycleScope.launch {
            val localFile = File(ctx.cacheDir, "avatar_${System.currentTimeMillis()}.jpg")
            try {
                withContext(Dispatchers.IO) {
                    compressAvatarImage(ctx, uri, localFile)
                }

                val uploadRes = CloudUploader.uploadFile(localFile, "image/jpeg")
                val finalUrl = uploadRes.getOrElse {
                    try {
                        val fileName = "avatar_${uid}_${UUID.randomUUID()}.jpg"
                        val storageRef = FirebaseStorage.getInstance().reference.child("avatars/$fileName")
                        storageRef.putFile(Uri.fromFile(localFile)).await()
                        storageRef.downloadUrl.await().toString()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("ProfileFragment", "Cadangan unggahan gagal: ${error.javaClass.simpleName}")
                        null
                    }
                }

                if (!isAdded || _binding == null) return@launch

                if (finalUrl != null && (finalUrl.startsWith("http://") || finalUrl.startsWith("https://"))) {
                    ctx.imageLoader.enqueue(
                        ImageRequest.Builder(ctx).data(finalUrl).build()
                    )
                    val updateRes = authRepository.updateProfilePhoto(uid, finalUrl)
                    if (!isAdded || _binding == null) return@launch
                    updateRes.fold(
                        onSuccess = {
                            binding.ivAvatar.load(finalUrl) {
                                crossfade(true)
                                transformations(CircleCropTransformation())
                                placeholder(R.drawable.ic_person)
                                error(R.drawable.ic_person)
                            }
                            Toast.makeText(ctx, "Foto profil berhasil diperbarui", Toast.LENGTH_SHORT).show()
                            observeUserData()
                        },
                        onFailure = { e ->
                            Toast.makeText(ctx, Constants.translateError(e, "Foto profil gagal disimpan. Coba lagi."), Toast.LENGTH_LONG).show()
                        }
                    )
                } else {
                    Toast.makeText(ctx, "Foto profil gagal diunggah. Coba lagi.", Toast.LENGTH_LONG).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (isAdded) {
                    Toast.makeText(ctx, Constants.translateError(e, "Foto tidak bisa dibuka. Pilih foto lain."), Toast.LENGTH_LONG).show()
                }
            } finally {
                localFile.delete()
                if (_binding != null) {
                    binding.btnChangeAvatar.isEnabled = true
                }
            }
        }
    }

    private fun copyUriToFile(ctx: android.content.Context, uri: Uri, targetFile: File) {
        val inputStream = ctx.contentResolver.openInputStream(uri)
            ?: throw UserMessage("Foto tidak bisa dibuka. Pilih foto lain.")
        var totalBytes = 0L
        inputStream.use { input ->
            FileOutputStream(targetFile).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    totalBytes += read
                }
                output.flush()
            }
        }
        if (totalBytes <= 0L || !targetFile.exists() || targetFile.length() <= 0L) {
            targetFile.delete()
            throw UserMessage("Foto kosong. Pilih foto lain.")
        }
    }

    private fun decodeSampledBitmap(file: File, maxDim: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxDim * 2 || boundsOpts.outHeight / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }
        return try {
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    // Salin gambar ke cache, perbaiki orientasi EXIF, kecilkan maksimal 400px, lalu kompres jadi JPEG.
    private fun compressAvatarImage(ctx: android.content.Context, uri: Uri, targetFile: File) {
        val rawTemp = File(ctx.cacheDir, "raw_avatar_${System.currentTimeMillis()}.tmp")
        try {
            copyUriToFile(ctx, uri, rawTemp)

            val orientation = try {
                ExifInterface(rawTemp.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val maxDim = 400
            var bitmap = decodeSampledBitmap(rawTemp, maxDim)
            if (bitmap != null) {
                bitmap = applyExifOrientation(bitmap, orientation)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(rawTemp)
                bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    if (w > maxDim || h > maxDim) {
                        val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
                        decoder.setTargetSize(
                            (w * ratio).toInt().coerceAtLeast(1),
                            (h * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }

            val decoded = bitmap
                ?: throw UserMessage("Foto tidak bisa dibuka. Pilih foto JPG, PNG, atau WebP lain.")

            val ratio = minOf(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height, 1f)
            val scaled = if (ratio < 1f) {
                val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            try {
                FileOutputStream(targetFile).use { out ->
                    if (!scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)) {
                        throw IOException("Gagal mengompresi gambar ke JPEG.")
                    }
                }
            } finally {
                scaled.recycle()
            }

            if (!targetFile.exists() || targetFile.length() <= 0L) {
                throw IOException("Hasil kompresi foto kosong.")
            }
        } finally {
            rawTemp.delete()
        }
    }

    // Konfirmasi keluar akun, hentikan LibrarySyncService, lalu arahkan ulang ke LoginActivity.
    private fun showLogoutDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle("Keluar Akun")
            .setMessage("Apakah Anda yakin ingin keluar?")
            .setPositiveButton("Keluar") { _, _ ->
                val app = requireContext().applicationContext
                com.example.perpustakaan2.util.LibrarySyncService.stop(app)
                lifecycleScope.launch {
                    withTimeoutOrNull(2_000) { LibraryDeviceWorker.detach(app) }
                    authRepository.logout()
                    androidx.core.app.NotificationManagerCompat.from(app).cancelAll()
                    val intent = Intent(app, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    app.startActivity(intent)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
