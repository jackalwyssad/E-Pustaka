// Pembaca buku aman (FLAG_SECURE) yang memuat gambar halaman langsung dari server tanpa menyimpan PDF di perangkat.
// Terhubung ke EpustakaApi (/reader/:bookId, /reader/:bookId/page/:n, /reader/:bookId/progress), LoanRepository, dan FirebaseAuth.
package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.repository.ApiError
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.data.repository.LoanRepository
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

class SecureReaderActivity : AppCompatActivity() {
    companion object {
        fun open(context: Context, book: String, access: String, start: Int = 0, loan: String = "") =
            Intent(context, SecureReaderActivity::class.java)
                .putExtra("book", book).putExtra("access", access).putExtra("page", start).putExtra("loan", loan)
    }

    private val api = EpustakaApi()
    private val book by lazy { intent.getStringExtra("book").orEmpty() }
    private val access by lazy { intent.getStringExtra("access") ?: "preview" }
    private val loan by lazy { intent.getStringExtra("loan").orEmpty() }
    private val readerPath by lazy { "/reader/$book" }
    private lateinit var image: ImageView
    private lateinit var label: TextView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var previous: MaterialButton
    private lateinit var next: MaterialButton
    private var session: Job? = null
    private var request: Job? = null
    private var persist: Job? = null
    private var pageNumber = 0
    private var maxPage = 0
    private var totalPages = 0
    private var zoom = 1f
    private var endsElapsed = Long.MAX_VALUE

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
        val frame = android.widget.FrameLayout(this)
        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Halaman buku"
        }
        frame.addView(image, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        label = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.text_primary))
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }
        root.addView(label)
        val buttons = LinearLayout(this).apply { gravity = Gravity.CENTER }
        previous = MaterialButton(this).apply { text = "Sebelumnya"; isAllCaps = false; isEnabled = false }
        next = MaterialButton(this).apply { text = "Selanjutnya"; isAllCaps = false; isEnabled = false }
        buttons.addView(previous)
        buttons.addView(next)
        previous.setOnClickListener { loadPage(pageNumber - 1) }
        next.setOnClickListener { loadPage(pageNumber + 1) }
        root.addView(buttons)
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
        image.setImageDrawable(null)
        previous.isEnabled = false
        next.isEnabled = false
        super.onStop()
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
        totalPages = result.getInt("totalPages")
        val remaining = result.optLong("endsAt") - result.getLong("serverNow")
        endsElapsed = if (access == "preview") Long.MAX_VALUE else SystemClock.elapsedRealtime() + remaining
        if (pageNumber == 0) pageNumber = result.optInt("savedPage").takeIf { it > 0 }
            ?: intent.getIntExtra("page", 1).coerceAtLeast(1)
        toolbar.title = result.getString("title")
    }

    // Unduh bitmap satu halaman dari server, perbarui indikator, lalu simpan progres halaman.
    private fun loadPage(number: Int) {
        if (number !in 1..maxPage) return
        request?.cancel()
        image.setImageDrawable(null)
        resetZoom()
        label.text = "Memuat halaman $number…"
        request = lifecycleScope.launch {
            try {
                val bitmap = api.page(book, number, access)
                if (SystemClock.elapsedRealtime() >= endsElapsed) {
                    clearPage(ApiError(403, "Akses baca sudah berakhir."))
                    return@launch
                }
                pageNumber = number
                image.setImageBitmap(bitmap)
                image.contentDescription = "Halaman $number"
                label.text = if (access == "preview") "Cuplikan · $number / $maxPage" else "Halaman $number / $maxPage"
                previous.isEnabled = number > 1
                next.isEnabled = number < maxPage
                saveProgress(number)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                clearPage(error)
            }
        }
    }

    // Kosongkan gambar saat gagal; jika akses habis (403) pada mode penuh, tawarkan pindah ke cuplikan.
    private fun clearPage(error: Exception) {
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

    // Simpan halaman terakhir secara berurutan ke endpoint reader backend dan koleksi pinjaman lokal.
    private fun saveProgress(number: Int) {
        if (access == "preview") return
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val earlier = persist
        persist = lifecycleScope.launch {
            earlier?.join()
            try {
                api.post("$readerPath/progress?access=$access", JSONObject().put("page", number))
                if (access == "loan" && loan.isNotBlank()) {
                    LoanRepository().updateReadingProgress(loan, uid, number, totalPages)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Gagal simpan progres tidak perlu mengganggu sesi baca yang sedang berjalan.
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
