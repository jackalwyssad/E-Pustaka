package com.example.perpustakaan2.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.LoanRepository
import com.example.perpustakaan2.data.repository.QueueRepository
import com.example.perpustakaan2.databinding.ActivityMainBinding
import com.example.perpustakaan2.ui.fragment.BookshelfFragment
import com.example.perpustakaan2.ui.fragment.HomeFragment
import com.example.perpustakaan2.ui.fragment.ProfileFragment
import com.example.perpustakaan2.ui.fragment.SearchFragment
import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.LibrarySyncService
import com.example.perpustakaan2.util.NotificationHelper
import com.example.perpustakaan2.util.ReminderWorker
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val authRepository = AuthRepository()
    private val loanRepository = LoanRepository()
    private val queueRepository = QueueRepository()

    private val homeFragment = HomeFragment()
    private val searchFragment = SearchFragment()
    private val bookshelfFragment = BookshelfFragment()
    private val profileFragment = ProfileFragment()

    private var latestLoans: List<Loan> = emptyList()
    private var latestQueues: List<QueueEntry> = emptyList()
    private var autoBorrowQueueListener: ListenerRegistration? = null

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            LibrarySyncService.start(this)
            checkLoanReminders(latestLoans)
            checkQueueReminders(latestQueues)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupBottomNavigation()
        NotificationHelper.ensureChannel(this)
        ReminderWorker.schedule(this)
        LibrarySyncService.start(this)
        requestNotificationPermissionOnce()
        observeReminders()

        if (savedInstanceState == null) {
            loadFragment(homeFragment)
        }
    }

    private fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !NotificationHelper.hasNotificationPermission(this)
        ) {
            if (!NotificationHelper.hasAskedPermission(this) ||
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                NotificationHelper.markPermissionAsked(this)
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                // Jika sebelumnya ditolak permanen, tawarkan buka Pengaturan Notifikasi
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Aktifkan Notifikasi")
                    .setMessage("Izin notifikasi diperlukan agar pengingat antrian buku dan batas waktu pinjaman dapat muncul di HP ini.")
                    .setPositiveButton("Pengaturan") { _, _ ->
                        val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                        }
                        startActivity(intent)
                    }
                    .setNegativeButton("Nanti", null)
                    .show()
            }
        }
    }

    private fun observeReminders() {
        val uid = authRepository.currentUser?.uid ?: return
        lifecycleScope.launch {
            launch {
                loanRepository.getActiveLoansFlow(uid).collectLatest { loans ->
                    latestLoans = loans
                    checkLoanReminders(loans)
                }
            }
            launch {
                queueRepository.getUserQueuesFlow(uid).collectLatest { queues ->
                    latestQueues = queues
                    checkQueueReminders(queues)
                }
            }
        }

        // Pantau antrian yang otomatis berubah menjadi "dipinjam" (tetap aktif meski app diminimize)
        autoBorrowQueueListener = FirebaseFirestore.getInstance()
            .collection(Constants.COLLECTION_QUEUE)
            .whereEqualTo("userId", uid)
            .whereEqualTo("status", "dipinjam")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                for (doc in snapshot.documents) {
                    val autoTime = doc.getLong("tanggalDipinjamOtomatis") ?: 0L
                    if (autoTime > 0L) {
                        NotificationHelper.notifyAutoBorrowedFromQueue(this, QueueEntry.fromSnapshot(doc))
                    }
                }
            }
    }

    override fun onDestroy() {
        super.onDestroy()
        autoBorrowQueueListener?.remove()
        autoBorrowQueueListener = null
    }

    private fun checkLoanReminders(loans: List<Loan>) {
        val now = System.currentTimeMillis()
        val regularThresholdMillis = 24L * Constants.MILLIS_PER_HOUR
        val kilatThresholdMillis = 15L * 60_000L

        for (loan in loans) {
            val remaining = loan.tanggalJatuhTempo - now
            if (remaining <= 0L) continue

            val isWithinWindow = if (loan.tipe == Constants.TIPE_KILAT) {
                remaining <= kilatThresholdMillis
            } else {
                remaining <= regularThresholdMillis
            }

            if (isWithinWindow) {
                NotificationHelper.notifyLoanDueSoon(this, loan, remaining)
            }
        }
    }

    private fun checkQueueReminders(queues: List<QueueEntry>) {
        for (queue in queues) {
            if (queue.status == Constants.STATUS_TERSEDIA) {
                NotificationHelper.notifyQueueAvailable(this, queue)
            }
        }
    }

    private fun setupBottomNavigation() {
        binding.bottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> {
                    loadFragment(homeFragment)
                    true
                }
                R.id.nav_search -> {
                    loadFragment(searchFragment)
                    true
                }
                R.id.nav_bookshelf -> {
                    loadFragment(bookshelfFragment)
                    true
                }
                R.id.nav_profile -> {
                    loadFragment(profileFragment)
                    true
                }
                else -> false
            }
        }
    }

    private fun loadFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
    }

    fun navigateToSearch() {
        binding.bottomNavigation.selectedItemId = R.id.nav_search
    }
}
