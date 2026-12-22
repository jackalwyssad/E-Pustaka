package com.example.perpustakaan2.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.databinding.ActivityLoginBinding
import com.example.perpustakaan2.databinding.DialogForgotPasswordBinding
import com.example.perpustakaan2.util.Constants
import kotlinx.coroutines.launch

// Halaman masuk akun (member/admin), reset kata sandi, dan opsi lanjut sebagai tamu.
// Memakai layout activity_login.xml dan dialog_forgot_password.xml, terhubung ke AuthRepository.
// Mengarahkan admin ke AdminDashboardActivity, member atau tamu ke MainActivity, dan pendaftaran ke RegisterActivity.
class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private val authRepository = AuthRepository()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupListeners()
    }

    // Tangani klik masuk akun, lupa kata sandi, mode tamu, dan pindah ke halaman daftar.
    private fun setupListeners() {
        binding.btnLogin.setOnClickListener {
            val email = binding.etEmail.text.toString().trim()
            val password = binding.etPassword.text.toString().trim()

            if (email.isEmpty() || password.isEmpty()) {
                Toast.makeText(this, "Harap isi email dan kata sandi", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            binding.btnLogin.isEnabled = false
            lifecycleScope.launch {
                val result = authRepository.login(email, password)
                binding.btnLogin.isEnabled = true
                result.fold(
                    onSuccess = { user ->
                        val destination = if (user.role.equals(Constants.ROLE_ADMIN, ignoreCase = true)) {
                            AdminDashboardActivity::class.java
                        } else {
                            MainActivity::class.java
                        }
                        startActivity(Intent(this@LoginActivity, destination))
                        finish()
                    },
                    onFailure = { e ->
                        val msg = Constants.translateError(e, "Belum bisa masuk. Coba lagi.")
                        Toast.makeText(this@LoginActivity, msg, Toast.LENGTH_LONG).show()
                    }
                )
            }
        }

        binding.tvForgotPassword.setOnClickListener {
            showForgotPasswordDialog()
        }

        binding.btnGuest.setOnClickListener {
            authRepository.logout()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }

        binding.tvRegisterLink.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }
    }

    // Tampilkan dialog input email untuk mengirim tautan reset kata sandi lewat AuthRepository.
    private fun showForgotPasswordDialog() {
        val dialogBinding = DialogForgotPasswordBinding.inflate(layoutInflater)
        val currentEmailInput = binding.etEmail.text.toString().trim()
        if (currentEmailInput.isNotEmpty()) {
            dialogBinding.etForgotEmail.setText(currentEmailInput)
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setPositiveButton("Kirim Link", null)
            .setNegativeButton("Batal", null)
            .create()

        dialog.setOnShowListener {
            val positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positiveBtn.setOnClickListener {
                val email = dialogBinding.etForgotEmail.text.toString().trim()
                if (email.isEmpty()) {
                    dialogBinding.tilForgotEmail.error = "Masukkan alamat email Anda"
                    return@setOnClickListener
                }
                if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                    dialogBinding.tilForgotEmail.error = "Format email tidak valid"
                    return@setOnClickListener
                }
                dialogBinding.tilForgotEmail.error = null

                dialogBinding.pbForgotLoading.visibility = View.VISIBLE
                positiveBtn.isEnabled = false

                lifecycleScope.launch {
                    val result = authRepository.sendPasswordReset(email)
                    dialogBinding.pbForgotLoading.visibility = View.GONE
                    positiveBtn.isEnabled = true

                    result.fold(
                        onSuccess = { message ->
                            dialog.dismiss()
                            AlertDialog.Builder(this@LoginActivity)
                                .setTitle("Link Reset Terkirim")
                                .setMessage(message)
                                .setPositiveButton("Mengerti", null)
                                .show()
                        },
                        onFailure = { e ->
                            val errorMsg = Constants.translateError(e, "Tautan penggantian sandi gagal dikirim. Coba lagi.")
                            dialogBinding.tilForgotEmail.error = errorMsg
                            Toast.makeText(this@LoginActivity, errorMsg, Toast.LENGTH_LONG).show()
                        }
                    )
                }
            }
        }

        dialog.show()
    }
}
