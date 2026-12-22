// Layar pembuka aplikasi yang menentukan halaman awal sesuai status login dan sesi admin.
// Terhubung ke AuthRepository lalu mengarahkan ke LoginActivity, AdminDashboardActivity, atau MainActivity.
package com.example.perpustakaan2.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.databinding.ActivitySplashBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding
    private val authRepository = AuthRepository()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Tahan layar pembuka 1,5 detik sebelum pindah ke halaman tujuan sesuai peran pengguna.
        lifecycleScope.launch {
            delay(1500)
            val destination = when {
                authRepository.currentUser == null -> LoginActivity::class.java
                authRepository.hasCurrentAdminSession() -> AdminDashboardActivity::class.java
                authRepository.currentUser?.isEmailVerified != true -> {
                    authRepository.logout()
                    LoginActivity::class.java
                }
                else -> MainActivity::class.java
            }
            startActivity(Intent(this@SplashActivity, destination))
            finish()
        }
    }
}
