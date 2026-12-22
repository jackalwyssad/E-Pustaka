// Halaman manajemen daftar anggota perpustakaan khusus admin untuk melihat pengguna dan mengubah peran.
// Terhubung ke UserRepository (Firestore koleksi users) dan UserAdapter.
package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.adapter.UserAdapter
import com.example.perpustakaan2.data.model.User
import com.example.perpustakaan2.data.repository.UserRepository
import com.example.perpustakaan2.databinding.ActivityUserListBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class UserListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUserListBinding
    private val userRepository = UserRepository()
    private lateinit var adapter: UserAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUserListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        observeUsers()
    }

    private fun setupToolbar() {
        binding.toolbarUsers.setNavigationOnClickListener { finish() }
    }

    private fun setupRecyclerView() {
        adapter = UserAdapter { user ->
            toggleUserRole(user)
        }
        binding.rvUsers.apply {
            layoutManager = LinearLayoutManager(this@UserListActivity)
            this.adapter = this@UserListActivity.adapter
        }
    }

    // Dengarkan daftar seluruh pengguna secara realtime dari Firestore.
    private fun observeUsers() {
        lifecycleScope.launch {
            userRepository.getAllUsersFlow().collectLatest { users ->
                adapter.submitList(users)
                binding.tvEmptyUsers.visibility = if (users.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    // Minta konfirmasi admin lalu ubah peran pengguna antara admin dan member.
    private fun toggleUserRole(user: User) {
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid == user.id) {
            Toast.makeText(this, "Tidak dapat mengubah peran sendiri.", Toast.LENGTH_SHORT).show()
            return
        }
        val newRole = if (user.role.equals("admin", ignoreCase = true)) "member" else "admin"
        val actionText = if (newRole == "admin") "menaikkan menjadi Admin" else "menurunkan menjadi Member"

        AlertDialog.Builder(this)
            .setTitle("Ubah Peran Anggota")
            .setMessage("Apakah Anda yakin ingin $actionText untuk ${user.displayName}?")
            .setPositiveButton("Ubah Peran") { _, _ ->
                lifecycleScope.launch {
                    val res = userRepository.updateUserRole(user.id, newRole)
                    res.fold(
                        onSuccess = {
                            Toast.makeText(this@UserListActivity, "Peran diubah. Pengguna perlu masuk kembali untuk memperbarui akses.", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@UserListActivity, Constants.translateError(e, "Peran pengguna gagal diubah. Coba lagi."), Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
