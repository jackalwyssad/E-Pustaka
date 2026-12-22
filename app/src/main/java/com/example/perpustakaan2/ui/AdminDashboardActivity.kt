package com.example.perpustakaan2.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.R
import com.example.perpustakaan2.adapter.AdminBookAdapter
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.data.model.User
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.BookRepository
import com.example.perpustakaan2.data.repository.CategoryRepository
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.data.repository.UserRepository
import com.example.perpustakaan2.databinding.ActivityAdminDashboardBinding
import com.example.perpustakaan2.databinding.DialogChangeAdminPasswordBinding
import com.example.perpustakaan2.databinding.DialogPlusPriceBinding
import com.example.perpustakaan2.util.Constants
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

// Halaman utama admin untuk memantau ringkasan katalog, pengguna, dan pinjaman aktif.
// Memakai layout activity_admin_dashboard.xml, dialog_plus_price.xml, dan dialog_change_admin_password.xml.
// Terhubung ke BookRepository, CategoryRepository, UserRepository, LoanRepository, AuthRepository, dan EpustakaApi (/admin/plus/price).
// Menjadi pintu masuk ke AddEditBookActivity, ManageCategoriesActivity, UserListActivity, AdminLoansActivity, dan AdminReportsActivity.
class AdminDashboardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminDashboardBinding

    private val bookRepository = BookRepository()
    private val categoryRepository = CategoryRepository()
    private val userRepository = UserRepository()
    private val loanRepository = LoanRepository()
    private val authRepository = AuthRepository()

    private var demoUsers: List<User> = emptyList()
    private lateinit var adminBookAdapter: AdminBookAdapter

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        setupListeners()
        observeData()
    }

    override fun onResume() {
        super.onResume()
        if (EpustakaApi.configured) loadLoanDemo(openDialog = false)
    }

    private fun loadLoanDemo(openDialog: Boolean) {
        if (!binding.btnLoanDemo.isEnabled) return
        binding.btnLoanDemo.isEnabled = false
        lifecycleScope.launch {
            try {
                val settings = EpustakaApi().get("/admin/library/demo")
                showDemoState(settings)
                if (openDialog && !isFinishing) showLoanDemoDialog(settings, demoUsers, ::showDemoState)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                binding.btnLoanDemo.text = "Mode Demo Peminjaman"
                if (openDialog) Toast.makeText(this@AdminDashboardActivity,
                    Constants.translateError(error, "Pengaturan demo gagal dimuat."), Toast.LENGTH_LONG).show()
            } finally {
                binding.btnLoanDemo.isEnabled = true
            }
        }
    }

    private fun showDemoState(settings: JSONObject) {
        binding.btnLoanDemo.text = if (settings.getBoolean("enabled")) "Mode Demo Peminjaman (Aktif)"
            else "Mode Demo Peminjaman (Nonaktif)"
    }

    private fun setupToolbar() {
        binding.toolbarAdmin.setNavigationOnClickListener {
            if (isTaskRoot) {
                startActivity(Intent(this, MainActivity::class.java))
            }
            finish()
        }
    }

    // Siapkan daftar buku katalog admin dengan tombol edit dan hapus per item.
    private fun setupRecyclerView() {
        adminBookAdapter = AdminBookAdapter(
            onEditClick = { book ->
                val intent = Intent(this, AddEditBookActivity::class.java).apply {
                    putExtra(AddEditBookActivity.EXTRA_BOOK_ID, book.id)
                }
                startActivity(intent)
            },
            onDeleteClick = { book ->
                showDeleteBookDialog(book)
            }
        )
        binding.rvAdminBooks.apply {
            layoutManager = LinearLayoutManager(this@AdminDashboardActivity)
            adapter = adminBookAdapter
            isNestedScrollingEnabled = false
        }
    }

    // Pasang navigasi menu admin, pengaturan harga Plus, ganti sandi, tambah buku, dan seed data contoh.
    private fun setupListeners() {
        binding.cardManageBooks.setOnClickListener {
            binding.scrollAdmin.smoothScrollTo(0, binding.layoutAdminCatalogHeader.top)
            Toast.makeText(this, "Menampilkan Katalog & Koleksi Buku", Toast.LENGTH_SHORT).show()
        }

        binding.btnQuickAddBookHeader.setOnClickListener {
            startActivity(Intent(this, AddEditBookActivity::class.java))
        }

        binding.btnManageCategories.setOnClickListener {
            startActivity(Intent(this, ManageCategoriesActivity::class.java))
        }

        binding.btnManageUsers.setOnClickListener {
            startActivity(Intent(this, UserListActivity::class.java))
        }

        binding.cardMonitorLoans.setOnClickListener {
            startActivity(Intent(this, AdminLoansActivity::class.java))
        }
        binding.btnAdminReports.setOnClickListener {
            startActivity(Intent(this, AdminReportsActivity::class.java))
        }
        binding.btnLoanDemo.setOnClickListener { loadLoanDemo(openDialog = true) }
        binding.btnPlusPrice.setOnClickListener { loadPlusPrice() }
        binding.btnChangeAdminPassword.visibility = if (EpustakaApi.protectedBuild) View.VISIBLE else View.GONE
        binding.btnChangeAdminPassword.setOnClickListener { showChangePasswordDialog() }

        binding.fabAddBook.setOnClickListener {
            startActivity(Intent(this, AddEditBookActivity::class.java))
        }

        if (EpustakaApi.protectedBuild) binding.btnSeedDummy.visibility = View.GONE
        binding.btnSeedDummy.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Inisialisasi Data Contoh")
                .setMessage("Apakah Anda ingin mengisi database dengan katalog buku dan kategori bawaan?")
                .setPositiveButton("Mulai Seed") { _, _ ->
                    lifecycleScope.launch {
                        val res = bookRepository.seedDummyDataToFirestore()
                        res.fold(
                            onSuccess = {
                                Toast.makeText(this@AdminDashboardActivity, "Data contoh berhasil dimuat!", Toast.LENGTH_SHORT).show()
                            },
                            onFailure = { e ->
                                Toast.makeText(this@AdminDashboardActivity, Constants.translateError(e, "Data contoh gagal dimuat. Coba lagi."), Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }
                .setNegativeButton("Batal", null)
                .show()
        }
    }

    // Ambil pengaturan harga E-Pustaka Plus dari server sebelum membuka dialog ubah harga.
    private fun loadPlusPrice() = lifecycleScope.launch {
        binding.btnPlusPrice.isEnabled = false
        try {
            val settings = EpustakaApi().get("/admin/plus/price")
            showPlusPriceDialog(settings)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Toast.makeText(this@AdminDashboardActivity, Constants.translateError(error, "Harga langganan belum bisa dimuat. Coba lagi."), Toast.LENGTH_LONG).show()
        } finally {
            binding.btnPlusPrice.isEnabled = true
        }
    }

    // Tampilkan dialog ubah harga langganan Plus lengkap dengan validasi rentang dan tombol preset.
    private fun showPlusPriceDialog(settings: JSONObject) {
        val minimum = settings.getLong("minimum")
        val maximum = settings.getLong("maximum")
        val currentPrice = settings.getLong("price")

        val dialogBinding = DialogPlusPriceBinding.inflate(layoutInflater)
        dialogBinding.tvCurrentPlusPrice.text = rupiah(currentPrice)
        dialogBinding.tvPriceRangeHint.text = "Rentang yang diizinkan: ${rupiah(minimum)} s/d ${rupiah(maximum)}"
        dialogBinding.etPlusPrice.setText(currentPrice.toString())
        dialogBinding.etPlusPrice.setSelection(dialogBinding.etPlusPrice.text?.length ?: 0)

        fun updatePreview(raw: String) {
            val parsed = raw.trim().toLongOrNull()
            if (parsed != null && parsed > 0) {
                dialogBinding.tvPricePreview.text = "Tagihan baru: ${rupiah(parsed)} untuk 30 hari"
                dialogBinding.tvPricePreview.visibility = View.VISIBLE
            } else {
                dialogBinding.tvPricePreview.visibility = View.GONE
            }
        }
        updatePreview(currentPrice.toString())
        dialogBinding.etPlusPrice.doAfterTextChanged {
            dialogBinding.tilPlusPrice.error = null
            updatePreview(it?.toString().orEmpty())
        }

        val presets = listOf(15_000L, 25_000L, 50_000L).filter { it in minimum..maximum }
        if (presets.isNotEmpty()) {
            dialogBinding.layoutPricePresets.visibility = View.VISIBLE
            presets.forEachIndexed { idx, preset ->
                val chip = TextView(this).apply {
                    text = rupiah(preset)
                    textSize = 12f
                    setTextColor(getColor(R.color.primary))
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setBackgroundResource(R.drawable.bg_chip)
                    setPadding(dpToPx(12), dpToPx(8), dpToPx(12), dpToPx(8))
                    setOnClickListener {
                        dialogBinding.etPlusPrice.setText(preset.toString())
                        dialogBinding.etPlusPrice.setSelection(dialogBinding.etPlusPrice.text?.length ?: 0)
                    }
                }
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dpToPx(8)
                }
                dialogBinding.layoutPricePresets.addView(chip, lp)
            }
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()

        dialogBinding.btnCancelPlusPrice.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSavePlusPrice.setOnClickListener {
            val price = dialogBinding.etPlusPrice.text?.toString()?.trim()?.toLongOrNull()
            if (price == null || price !in minimum..maximum) {
                dialogBinding.tilPlusPrice.error = "Harga harus antara ${rupiah(minimum)} dan ${rupiah(maximum)}."
                return@setOnClickListener
            }
            lifecycleScope.launch {
                dialogBinding.tilPlusPrice.error = null
                dialogBinding.etPlusPrice.isEnabled = false
                dialogBinding.btnSavePlusPrice.isEnabled = false
                dialogBinding.btnCancelPlusPrice.isEnabled = false
                dialogBinding.pbPlusPriceLoading.visibility = View.VISIBLE
                dialog.setCancelable(false)
                try {
                    EpustakaApi().post("/admin/plus/price", JSONObject().put("price", price))
                    dialog.dismiss()
                    Toast.makeText(this@AdminDashboardActivity, "Harga ${rupiah(price)} berhasil disimpan.", Toast.LENGTH_LONG).show()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    dialogBinding.tilPlusPrice.error = Constants.translateError(error, "Harga langganan gagal disimpan. Coba lagi.")
                } finally {
                    dialogBinding.etPlusPrice.isEnabled = true
                    dialogBinding.btnSavePlusPrice.isEnabled = true
                    dialogBinding.btnCancelPlusPrice.isEnabled = true
                    dialogBinding.pbPlusPriceLoading.visibility = View.GONE
                    dialog.setCancelable(true)
                }
            }
        }
    }

    // Tampilkan dialog ganti kata sandi akun admin melalui AuthRepository.
    private fun showChangePasswordDialog() {
        val dialogBinding = DialogChangeAdminPasswordBinding.inflate(layoutInflater)
        val layouts = listOf(
            dialogBinding.tilOldPassword,
            dialogBinding.tilNewPassword,
            dialogBinding.tilConfirmPassword
        )
        val fields = listOf(
            dialogBinding.etOldPassword,
            dialogBinding.etNewPassword,
            dialogBinding.etConfirmPassword
        )
        dialogBinding.etOldPassword.doAfterTextChanged { dialogBinding.tilOldPassword.error = null }
        dialogBinding.etNewPassword.doAfterTextChanged { dialogBinding.tilNewPassword.error = null }
        dialogBinding.etConfirmPassword.doAfterTextChanged { dialogBinding.tilConfirmPassword.error = null }

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()

        dialogBinding.btnCancelChangePassword.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSaveChangePassword.setOnClickListener {
            val oldPassword = dialogBinding.etOldPassword.text?.toString().orEmpty()
            val newPassword = dialogBinding.etNewPassword.text?.toString().orEmpty()
            val confirmPassword = dialogBinding.etConfirmPassword.text?.toString().orEmpty()
            layouts.forEach { it.error = null }

            when {
                oldPassword.isEmpty() -> dialogBinding.tilOldPassword.error = "Isi kata sandi sekarang."
                newPassword.length < 6 -> dialogBinding.tilNewPassword.error = "Kata sandi baru minimal 6 karakter."
                newPassword == oldPassword -> dialogBinding.tilNewPassword.error = "Pilih kata sandi baru yang berbeda."
                newPassword != confirmPassword -> dialogBinding.tilConfirmPassword.error = "Konfirmasi kata sandi belum sama."
                else -> lifecycleScope.launch {
                    fields.forEach { it.isEnabled = false }
                    dialogBinding.btnSaveChangePassword.isEnabled = false
                    dialogBinding.btnCancelChangePassword.isEnabled = false
                    dialogBinding.pbChangePasswordLoading.visibility = View.VISIBLE
                    dialog.setCancelable(false)
                    try {
                        authRepository.changeAdminPassword(oldPassword, newPassword)
                        fields.forEach { it.text?.clear() }
                        dialog.dismiss()
                        Toast.makeText(this@AdminDashboardActivity, "Kata sandi berhasil diganti.", Toast.LENGTH_LONG).show()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: FirebaseAuthWeakPasswordException) {
                        dialogBinding.tilNewPassword.error = "Pilih kata sandi yang lebih kuat."
                    } catch (_: FirebaseAuthInvalidCredentialsException) {
                        dialogBinding.tilOldPassword.error = "Kata sandi sekarang salah."
                    } catch (error: Exception) {
                        Toast.makeText(this@AdminDashboardActivity, Constants.translateError(error), Toast.LENGTH_LONG).show()
                    } finally {
                        fields.forEach { it.isEnabled = true }
                        dialogBinding.btnSaveChangePassword.isEnabled = true
                        dialogBinding.btnCancelChangePassword.isEnabled = true
                        dialogBinding.pbChangePasswordLoading.visibility = View.GONE
                        dialog.setCancelable(true)
                    }
                }
            }
        }
    }

    // Pantau perubahan daftar buku, jumlah kategori, pengguna, dan pinjaman aktif secara real-time.
    private fun observeData() {
        lifecycleScope.launch {
            bookRepository.getBooksFlow(includeDrafts = true).collectLatest { books ->
                adminBookAdapter.submitList(books)
                binding.tvAdminTotalBooks.text = "${books.size}"
                binding.tvAdminEmptyBooks.visibility = if (books.isEmpty()) View.VISIBLE else View.GONE
            }
        }

        lifecycleScope.launch {
            categoryRepository.getCategoriesFlow().collectLatest { cats ->
                binding.tvAdminTotalCategories.text = "${cats.size}"
            }
        }

        lifecycleScope.launch {
            userRepository.getAllUsersFlow().collectLatest { users ->
                demoUsers = users
                binding.tvAdminTotalUsers.text = "${users.size}"
            }
        }

        lifecycleScope.launch {
            loanRepository.getAllActiveLoansFlow().collectLatest { loans ->
                binding.tvAdminActiveLoansCount.text = "${loans.size} aktif"
            }
        }
    }

    // Konfirmasi sebelum menghapus buku beserta pinjaman aktif dan antreannya.
    private fun showDeleteBookDialog(book: Book) {
        AlertDialog.Builder(this)
            .setTitle("Hapus Buku")
            .setMessage("Apakah Anda yakin ingin menghapus buku \"${book.judul}\"?\n\nSemua peminjaman aktif dan antrian untuk buku ini akan otomatis dihentikan.")
            .setPositiveButton("Hapus") { _, _ ->
                lifecycleScope.launch {
                    val res = bookRepository.deleteBook(book.id)
                    res.fold(
                        onSuccess = {
                            Toast.makeText(this@AdminDashboardActivity, "Buku berhasil dihapus", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@AdminDashboardActivity, Constants.translateError(e, "Buku gagal dihapus. Coba lagi."), Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
