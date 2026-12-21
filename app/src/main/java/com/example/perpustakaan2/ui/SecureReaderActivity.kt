// Pembaca buku aman (FLAG_SECURE) yang memuat gambar halaman langsung dari server tanpa menyimpan PDF di perangkat.
// Terhubung ke EpustakaApi (/reader/:bookId, /reader/:bookId/page/:n, /reader/:bookId/progress) dan FirebaseAuth.
package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.repository.ApiError
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

class SecureReaderActivity : AppCompatActivity() {
    companion object {
        // Selesaikan halaman yang sudah tampil walaupun pembaca langsung ditutup.
        private val saves = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var persist: Job? = null

        fun open(context: Context, book: String, access: String, start: Int = 0) =
            Intent(context, SecureReaderActivity::class.java)
                .putExtra("book", book).putExtra("access", access).putExtra("page", start)
    }

    private val api = EpustakaApi()
    private val book by lazy { intent.getStringExtra("book").orEmpty() }
    private val access by lazy { intent.getStringExtra("access") ?: "preview" }
    private val readerPath by lazy { "/reader/$book" }
    private lateinit var image: ImageView
    private lateinit var progressBar: ProgressBar
    private lateinit var label: TextView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var previous: MaterialButton
    private lateinit var next: MaterialButton
    private var session: Job? = null
    private var request: Job? = null
    private var pageNumber = 0
    private var maxPage = 0
    private var zoom = 1f
    private var endsElapsed = Long.MAX_VALUE

    // Cache halaman hanya di RAM (tidak pernah ke disk) agar ganti halaman terasa instan tanpa memuat ulang.
    private val maxCacheKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 6L)
        .toInt()
        .coerceIn(8 * 1024, 28 * 1024)
    private val pageCache = object : LruCache<Int, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: Int, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val inFlight = mutableMapOf<Int, Deferred<Result<Bitmap>>>()
    private val fetchLimiter = Semaphore(3)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Blokir tangkapan layar dan perekaman layar selama pembaca aman terbuka.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        pageNumber = savedInstanceState?.getInt("page") ?: 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.background))
        }
        toolbar = MaterialToolbar(this).apply {
            title = "Baca Buku"
            setNavigationIcon(R.drawable.ic_arrow_back)
            setNavigationContentDescription("Kembali")
            setNavigationOnClickListener { finish() }
            menu.add("Ke halaman").setOnMenuItemClickListener { choosePage(); true }
            menu.add("Tambah / hapus penanda").setOnMenuItemClickListener { toggleBookmark(); true }
            menu.add("Buka penanda").setOnMenuItemClickListener { showBookmarks(); true }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
        val frame = FrameLayout(this)
        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Halaman buku"
        }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(getColor(R.color.primary))
            visibility = View.INVISIBLE
        }
        frame.addView(progressBar, FrameLayout.LayoutParams(-1, dp(3), Gravity.TOP))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        label = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.text_primary))
            setPadding(dp(14), dp(8), dp(14), dp(6))
        }
        root.addView(label)
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), dp(10))
        }
        previous = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Sebelumnya"
            isAllCaps = false
            isEnabled = false
            cornerRadius = dp(12)
            setTextColor(getColor(R.color.primary))
            strokeColor = ColorStateList.valueOf(getColor(R.color.outline))
            strokeWidth = dp(1)
        }
        next = MaterialButton(this).apply {
            text = "Selanjutnya"
            isAllCaps = false
            isEnabled = false
            cornerRadius = dp(12)
            setBackgroundColor(getColor(R.color.primary))
            setTextColor(getColor(R.color.white))
        }
        buttons.addView(previous, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
        buttons.addView(next, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(6) })
        previous.setOnClickListener { loadPage(pageNumber - 1) }
        next.setOnClickListener { loadPage(pageNumber + 1) }
        root.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        bindZoom()
    }

    // Mulai sesi baca dan jadwalkan pengecekan ulang masa akses maksimal tiap 30 detik atau tepat saat masa akses habis.
    override fun onStart() {
        super.onStart()
        session = lifecycleScope.launch {
            try {
                refreshAccess()
                loadPage(pageNumber.coerceIn(1, maxPage))
                while (true) {
                    delay((endsElapsed - SystemClock.elapsedRealtime()).coerceIn(1L, 30_000L))
                    if (SystemClock.elapsedRealtime() >= endsElapsed) {
                        request?.cancel()
                        evictAllPages()
                        image.setImageDrawable(null)
                        previous.isEnabled = false
                        next.isEnabled = false
                    }
                    refreshAccess()
                    if (image.drawable == null && request?.isActive != true) loadPage(pageNumber)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                request?.cancel()
                clearPage(error)
            }
        }
    }

    override fun onStop() {
        session?.cancel()
        request?.cancel()
        cancelInFlightPrefetches()
        progressBar.visibility = View.INVISIBLE
        image.setImageDrawable(null)
        previous.isEnabled = false
        next.isEnabled = false
        super.onStop()
    }

    override fun onDestroy() {
        evictAllPages()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", pageNumber)
        super.onSaveInstanceState(outState)
    }

    // Ambil metadata buku, batas halaman, dan sisa waktu akses dari server.
    private suspend fun refreshAccess() {
        require(book.matches(Regex("[\\w-]{1,120}"))) { "Identitas buku tidak valid." }
        val result = api.get("$readerPath?access=$access")
        maxPage = result.getInt("pages")
        val remaining = result.optLong("endsAt") - result.getLong("serverNow")
        endsElapsed = if (access == "preview") Long.MAX_VALUE else SystemClock.elapsedRealtime() + remaining
        if (pageNumber == 0) pageNumber = result.optInt("savedPage").takeIf { it > 0 }
            ?: intent.getIntExtra("page", 1).coerceAtLeast(1)
        toolbar.title = result.getString("title")
    }

    // Ambil halaman dari cache RAM jika ada, atau gabung ke unduhan latar belakang tanpa mengosongkan layar.
    private fun loadPage(number: Int) {
        if (number !in 1..maxPage) return
        request?.cancel()

        val cached = pageCache.get(number)
        if (cached != null) {
            if (SystemClock.elapsedRealtime() >= endsElapsed) {
                clearPage(ApiError(403, "Akses baca sudah berakhir."))
                return
            }
            progressBar.visibility = View.INVISIBLE
            applyLoadedPage(number, cached)
            return
        }

        val isInitialBlank = image.drawable == null
        if (isInitialBlank) {
            progressBar.visibility = View.VISIBLE
            label.text = "Memuat halaman $number..."
        }
        pageNumber = number
        previous.isEnabled = number > 1
        next.isEnabled = number < maxPage

        request = lifecycleScope.launch {
            val indicatorJob = if (!isInitialBlank) {
                launch {
                    delay(120L)
                    progressBar.visibility = View.VISIBLE
                }
            } else {
                null
            }
            try {
                val result = getOrFetchPage(number).await()
                indicatorJob?.cancel()
                progressBar.visibility = View.INVISIBLE
                val bitmap = result.getOrElse { err ->
                    throw (err as? Exception ?: Exception(err))
                }
                if (SystemClock.elapsedRealtime() >= endsElapsed) {
                    clearPage(ApiError(403, "Akses baca sudah berakhir."))
                    return@launch
                }
                applyLoadedPage(number, bitmap)
            } catch (error: CancellationException) {
                indicatorJob?.cancel()
                throw error
            } catch (error: Exception) {
                indicatorJob?.cancel()
                progressBar.visibility = View.INVISIBLE
                clearPage(error)
            }
        }
    }

    // Terapkan bitmap halaman ke layar, perbarui status tombol, simpan progres, dan prefetch halaman sekitar.
    private fun applyLoadedPage(number: Int, bitmap: Bitmap) {
        pageNumber = number
        resetZoom()
        image.setImageBitmap(bitmap)
        image.contentDescription = "Halaman $number"
        label.text = if (access == "preview") "Cuplikan · $number / $maxPage" else "Halaman $number / $maxPage"
        previous.isEnabled = number > 1
        next.isEnabled = number < maxPage
        saveProgress(number)
        prefetchAround(number)
    }

    // Unduh halaman satu kali per nomor halaman (deduplikasi) dengan batas 3 unduhan paralel.
    private fun getOrFetchPage(number: Int): Deferred<Result<Bitmap>> {
        inFlight[number]?.takeIf { it.isActive }?.let { return it }
        lateinit var task: Deferred<Result<Bitmap>>
        task = lifecycleScope.async {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    fetchLimiter.withPermit { api.page(book, number, access) }
                }
                if (SystemClock.elapsedRealtime() < endsElapsed) {
                    pageCache.put(number, bitmap)
                }
                Result.success(bitmap)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                if (inFlight[number] === task) {
                    inFlight.remove(number)
                }
            }
        }
        inFlight[number] = task
        return task
    }

    // Siapkan 3 halaman berikutnya dan 1 halaman sebelumnya di latar belakang supaya ganti halaman tanpa jeda.
    private fun prefetchAround(center: Int) {
        if (SystemClock.elapsedRealtime() >= endsElapsed) return
        val targets = listOf(center + 1, center + 2, center + 3, center - 1, center + 4)
            .filter { it in 1..maxPage }
        for (target in targets) {
            if (pageCache.get(target) == null && inFlight[target]?.isActive != true) {
                getOrFetchPage(target)
            }
        }
    }

    private fun cancelInFlightPrefetches() {
        inFlight.values.toList().forEach { it.cancel() }
        inFlight.clear()
    }

    private fun evictAllPages() {
        cancelInFlightPrefetches()
        pageCache.evictAll()
    }

    // Kosongkan gambar saat gagal; jika akses habis (403) pada mode penuh, tawarkan pindah ke cuplikan.
    private fun clearPage(error: Exception) {
        if (error is ApiError && error.status == 403) {
            evictAllPages()
        }
        image.setImageDrawable(null)
        previous.isEnabled = false
        next.isEnabled = false
        label.text = Constants.translateError(error, "Halaman belum bisa dimuat. Coba lagi.")
        if (error is ApiError && error.status == 403 && access != "preview" && !isFinishing) {
            session?.cancel()
            AlertDialog.Builder(this).setTitle("Akses baca berakhir")
                .setMessage("Buka cuplikan untuk melanjutkan membaca.")
                .setPositiveButton("Buka cuplikan") { _, _ -> startActivity(open(this, book, "preview")); finish() }
                .setNegativeButton("Kembali") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
        }
    }

    // Hanya halaman yang sudah ditampilkan, bukan cuplikan atau pramuat.
    private fun saveProgress(number: Int) {
        if (access == "preview") return
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val app = applicationContext
        val path = "$readerPath/progress?access=$access"
        val client = api
        val earlier = persist
        persist = saves.launch {
            earlier?.join()
            if (FirebaseAuth.getInstance().currentUser?.uid != uid) return@launch
            try {
                client.post(path, JSONObject().put("page", number).put("progressVersion", 2))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (FirebaseAuth.getInstance().currentUser?.uid == uid) {
                    Toast.makeText(app, "Progres baca belum tersimpan. Periksa koneksi.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun choosePage() {
        if (maxPage == 0) return
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "1–$maxPage"
        }
        AlertDialog.Builder(this).setTitle("Ke halaman").setView(input)
            .setPositiveButton("Buka") { _, _ -> input.text.toString().toIntOrNull()?.let(::loadPage) }
            .setNegativeButton("Batal", null).show()
    }

    private fun bookmarkKey(): String = "${FirebaseAuth.getInstance().currentUser?.uid ?: "guest"}/$book"
    private val bookmarks by lazy { getSharedPreferences("epustaka_page_bookmarks", MODE_PRIVATE) }

    // Tambah atau hapus penanda halaman di SharedPreferences per pengguna dan buku.
    private fun toggleBookmark() {
        if (pageNumber <= 0 || image.drawable == null) return
        val pages = bookmarks.getStringSet(bookmarkKey(), emptySet()).orEmpty().toMutableSet()
        val key = pageNumber.toString()
        val added = pages.add(key)
        if (!added) pages.remove(key)
        bookmarks.edit().putStringSet(bookmarkKey(), pages).apply()
        android.widget.Toast.makeText(this, if (added) "Penanda disimpan." else "Penanda dihapus.", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun showBookmarks() {
        val pages = bookmarks.getStringSet(bookmarkKey(), emptySet()).orEmpty()
            .mapNotNull(String::toIntOrNull).filter { it <= maxPage }.sorted()
        val dialog = AlertDialog.Builder(this).setTitle("Penanda buku").setNegativeButton("Tutup", null)
        if (pages.isEmpty()) dialog.setMessage("Belum ada penanda.")
        else dialog.setItems(pages.map { "Halaman $it" }.toTypedArray()) { _, i -> loadPage(pages[i]) }
        dialog.show()
    }

    private fun resetZoom() {
        zoom = 1f
        image.scaleX = zoom
        image.scaleY = zoom
        image.translationX = 0f
        image.translationY = 0f
    }

    // Pasang gestur pinch-to-zoom (1x sampai 4x) dan geser halaman dengan satu jari saat diperbesar.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun bindZoom() {
        val detector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
                image.scaleX = zoom
                image.scaleY = zoom
                if (zoom == 1f) resetZoom()
                return true
            }
        })
        var x = 0f
        var y = 0f
        (image.parent as android.view.View).setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_MOVE && zoom > 1f && !detector.isInProgress && event.pointerCount == 1) {
                val horizontal = image.width * (zoom - 1) / 2
                val vertical = image.height * (zoom - 1) / 2
                image.translationX = (image.translationX + event.x - x).coerceIn(-horizontal, horizontal)
                image.translationY = (image.translationY + event.y - y).coerceIn(-vertical, vertical)
            }
            x = event.x
            y = event.y
            true
        }
    }
}
