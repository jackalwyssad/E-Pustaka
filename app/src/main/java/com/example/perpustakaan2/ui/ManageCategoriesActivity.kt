package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.adapter.ManageCategoryAdapter
import com.example.perpustakaan2.data.model.Category
import com.example.perpustakaan2.data.repository.CategoryRepository
import com.example.perpustakaan2.databinding.ActivityManageCategoriesBinding
import com.example.perpustakaan2.databinding.DialogCategoryBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// Halaman kelola kategori buku (tambah, ubah nama, dan hapus) untuk admin.
// Memakai layout activity_manage_categories.xml dan dialog_category.xml dengan ManageCategoryAdapter.
// Terhubung ke CategoryRepository dan dibuka dari AdminDashboardActivity.
class ManageCategoriesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityManageCategoriesBinding
    private val categoryRepository = CategoryRepository()
    private lateinit var adapter: ManageCategoryAdapter
    private var currentCategories: List<Category> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityManageCategoriesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        setupListeners()
        observeCategories()
    }

    private fun setupToolbar() {
        binding.toolbarCategories.setNavigationOnClickListener { finish() }
    }

    // Pasang daftar kategori lengkap dengan aksi edit dan hapus per item.
    private fun setupRecyclerView() {
        adapter = ManageCategoryAdapter(
            onEditClick = { category -> showCategoryDialog(category) },
            onDeleteClick = { category -> showDeleteCategoryDialog(category) }
        )
        binding.rvManageCategories.apply {
            layoutManager = LinearLayoutManager(this@ManageCategoriesActivity)
            this.adapter = this@ManageCategoriesActivity.adapter
        }
    }

    private fun setupListeners() {
        binding.fabAddCategory.setOnClickListener {
            showCategoryDialog(null)
        }
    }

    // Pantau daftar kategori secara real-time dan tampilkan teks kosong jika belum ada data.
    private fun observeCategories() {
        lifecycleScope.launch {
            categoryRepository.getCategoriesFlow().collectLatest { list ->
                currentCategories = list
                adapter.submitList(list)
                binding.tvEmptyCategories.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    // Dialog tambah atau edit kategori dengan validasi nama kosong dan pencegahan duplikat.
    private fun showCategoryDialog(existing: Category?) {
        val dialogBinding = DialogCategoryBinding.inflate(LayoutInflater.from(this))
        val isEdit = existing != null

        if (isEdit) {
            dialogBinding.tvDialogCategoryTitle.text = "Edit Kategori"
            dialogBinding.etDialogCategoryName.setText(existing!!.namaKategori)
        }

        dialogBinding.etDialogCategoryName.doAfterTextChanged {
            dialogBinding.tilDialogCategoryName.error = null
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setPositiveButton("Simpan", null)
            .setNegativeButton("Batal", null)
            .create()

        dialog.setOnShowListener {
            val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            saveButton.setOnClickListener {
                val cleanName = CategoryRepository.cleanCategoryName(
                    dialogBinding.etDialogCategoryName.text?.toString().orEmpty()
                )

                if (cleanName.isEmpty()) {
                    dialogBinding.tilDialogCategoryName.error = "Nama kategori tidak boleh kosong"
                    Toast.makeText(this, "Nama kategori tidak boleh kosong", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                if (CategoryRepository.isDuplicateName(cleanName, currentCategories, excludeId = existing?.id)) {
                    val msg = "Kategori \"$cleanName\" sudah ada."
                    dialogBinding.tilDialogCategoryName.error = msg
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                saveButton.isEnabled = false
                lifecycleScope.launch {
                    val res = if (isEdit) {
                        categoryRepository.updateCategory(existing!!.copy(namaKategori = cleanName, iconEmoji = ""))
                    } else {
                        categoryRepository.addCategory(Category(namaKategori = cleanName, iconEmoji = ""))
                    }

                    res.fold(
                        onSuccess = {
                            dialog.dismiss()
                            Toast.makeText(this@ManageCategoriesActivity, "Kategori disimpan", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { e ->
                            saveButton.isEnabled = true
                            val message = Constants.translateError(e, "Kategori gagal disimpan. Coba lagi.")
                            dialogBinding.tilDialogCategoryName.error = message
                            Toast.makeText(this@ManageCategoriesActivity, message, Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
        }

        dialog.show()
    }

    // Konfirmasi admin sebelum menghapus kategori dari Firestore.
    private fun showDeleteCategoryDialog(category: Category) {
        AlertDialog.Builder(this)
            .setTitle("Hapus Kategori")
            .setMessage("Apakah Anda yakin ingin menghapus kategori \"${category.namaKategori}\"?")
            .setPositiveButton("Hapus") { _, _ ->
                lifecycleScope.launch {
                    val res = categoryRepository.deleteCategory(category.id)
                    res.fold(
                        onSuccess = {
                            Toast.makeText(this@ManageCategoriesActivity, "Kategori dihapus", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@ManageCategoriesActivity, Constants.translateError(e, "Kategori gagal dihapus. Coba lagi."), Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
