package com.example.perpustakaan2.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.adapter.AdminLoanAdapter
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.data.repository.UserRepository
import com.example.perpustakaan2.databinding.ActivityAdminLoansBinding
import com.example.perpustakaan2.util.Constants
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AdminLoansActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminLoansBinding
    private val loanRepository = LoanRepository()
    private val userRepository = UserRepository()
    private lateinit var adapter: AdminLoanAdapter
    private var userNames: Map<String, String> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminLoansBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        observeData()
    }

    private fun setupToolbar() {
        binding.toolbarAdminLoans.setNavigationOnClickListener { finish() }
    }

    private fun setupRecyclerView() {
        adapter = AdminLoanAdapter { loan ->
            showForceReturnDialog(loan)
        }
        binding.rvAdminLoans.apply {
            layoutManager = LinearLayoutManager(this@AdminLoansActivity)
            this.adapter = this@AdminLoansActivity.adapter
        }
    }

    private fun observeData() {
        lifecycleScope.launch {
            userRepository.getAllUsersFlow().collectLatest { users ->
                userNames = users.associate { user ->
                    val label = user.displayName.ifBlank { user.email }.ifBlank { user.id }
                    user.id to label
                }
                adapter.updateUserNames(userNames)
            }
        }

        lifecycleScope.launch {
            loanRepository.getAllActiveLoansFlow().collectLatest { loans ->
                adapter.submitList(loans)
                binding.tvEmptyAdminLoans.visibility = if (loans.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun showForceReturnDialog(loan: Loan) {
        val borrower = userNames[loan.userId]?.takeIf { it.isNotBlank() } ?: loan.userId
        AlertDialog.Builder(this)
            .setTitle("Kembalikan Paksa")
            .setMessage("Apakah Anda yakin ingin mengembalikan buku \"${loan.judulBuku}\" yang sedang dipinjam oleh $borrower?")
            .setPositiveButton("Kembalikan Paksa") { _, _ ->
                lifecycleScope.launch {
                    val res = loanRepository.returnBook(loan.id)
                    res.fold(
                        onSuccess = {
                            Toast.makeText(
                                this@AdminLoansActivity,
                                "Buku berhasil dikembalikan.",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onFailure = { e ->
                            Toast.makeText(
                                this@AdminLoansActivity,
                                Constants.translateError(e),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
