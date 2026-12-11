package com.example.perpustakaan2.ui

import android.Manifest
import android.content.ComponentCallbacks2
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.QueueEntry
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.EpustakaApi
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// Halaman utama member dengan navigasi bawah 4 tab: HomeFragment, SearchFragment, BookshelfFragment, dan ProfileFragment.
// Memakai layout activity_main.xml dan dialog_plus_promo.xml; terhubung ke AuthRepository, LoanRepository,
// QueueRepository, EpustakaApi (/plus), Firestore (antrean auto-pinjam), LibrarySyncService, dan ReminderWorker.
// Membuka PlusActivity saat pengguna memilih promo E-Pustaka Plus.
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
    private var promoCheckedFor: String? = null
    private var promoJob: Job? = null
    private var promoDialog: AlertDialog? = null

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

    // Minta izin notifikasi di Android 13+, atau arahkan ke pengaturan kalau sebelumnya ditolak permanen.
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

    // Pantau pinjaman aktif, antrean pengguna, dan antrean auto-pinjam untuk memicu notifikasi pengingat.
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

    // Kirim pengingat jatuh tempo jika pinjaman reguler tersisa <= 24 jam atau sesi kilat <= 15 menit.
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

    // Kirim notifikasi untuk antrean buku yang gilirannya sudah tersedia untuk diklaim.
    private fun checkQueueReminders(queues: List<QueueEntry>) {
        for (queue in queues) {
            if (queue.status == Constants.STATUS_TERSEDIA) {
                NotificationHelper.notifyQueueAvailable(this, queue)
            }
        }
    }

    // Hubungkan menu navigasi bawah ke masing-masing fragment utama.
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

    // Ganti fragment aktif di container lalu cek popup promo Plus saat masuk ke Beranda.
    private fun loadFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .runOnCommit { if (fragment is HomeFragment) showPlusPromo() }
            .commit()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::binding.isInitialized) showPlusPromo()
    }

    override fun onPostResume() {
        super.onPostResume()
        showPlusPromo()
    }

    override fun onStop() {
        super.onStop()
        promoDialog?.dismiss()
        promoDialog = null
    }

    // Reset penanda promo saat aplikasi masuk background agar dicek ulang ketika dibuka lagi.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            promoCheckedFor = null
        }
    }

    private fun canShowPlusPromo(uid: String): Boolean =
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !isFinishing && hasWindowFocus() &&
            authRepository.currentUser?.uid == uid && binding.bottomNavigation.selectedItemId == R.id.nav_home

    // Cek status langganan di /plus lalu tampilkan popup promo ke PlusActivity khusus member non-Plus.
    private fun showPlusPromo() {
        val uid = authRepository.currentUser?.uid ?: return
        if (!EpustakaApi.configured || promoCheckedFor == uid || promoJob?.isActive == true ||
            promoDialog?.isShowing == true || !canShowPlusPromo(uid)
        ) return
        promoJob = lifecycleScope.launch {
            try {
                if (authRepository.hasCurrentAdminSession()) {
                    promoCheckedFor = uid
                    return@launch
                }
                val api = EpustakaApi()
                val state = api.get("/plus")
                if (!canShowPlusPromo(uid)) return@launch
                val isAdmin = state.optBoolean("admin")
                val checkoutEnabled = state.optBoolean("checkoutEnabled")
                val isPlusActive = state.optLong("endsAt") > state.optLong("serverNow")
                val priceValue = state.optLong("price")
                if (isAdmin || !checkoutEnabled || isPlusActive || priceValue <= 0L) {
                    promoCheckedFor = uid
                    return@launch
                }
                val price = rupiah(priceValue)
                val promoBinding = com.example.perpustakaan2.databinding.DialogPlusPromoBinding.inflate(layoutInflater)
                promoBinding.tvPromoPrice.text = price
                val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                    .setView(promoBinding.root)
                    .create()
                dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                promoBinding.btnOpenPlusPromo.setOnClickListener {
                    dialog.dismiss()
                    startActivity(android.content.Intent(this@MainActivity, PlusActivity::class.java))
                }
                promoBinding.btnDismissPlusPromo.setOnClickListener { dialog.dismiss() }
                promoBinding.btnClosePromo.setOnClickListener { dialog.dismiss() }
                dialog.show()
                promoDialog = dialog
                promoCheckedFor = uid
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A later visit can retry when the connection is available.
            }
        }
    }

    // Pindah ke tab pencarian dari HomeFragment, bisa langsung aktifkan urutan terpopuler.
    fun navigateToSearch(sortByPopular: Boolean = false) {
        binding.bottomNavigation.selectedItemId = R.id.nav_search
        if (sortByPopular) {
            searchFragment.selectPopularSort()
        }
    }
}
