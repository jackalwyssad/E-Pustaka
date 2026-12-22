package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.UserMessage
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import coil.imageLoader
import coil.load
import coil.request.ImageRequest
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.data.model.Category
import com.example.perpustakaan2.data.repository.BookRepository
import com.example.perpustakaan2.data.repository.CategoryRepository
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.databinding.ActivityAddEditBookBinding
import com.example.perpustakaan2.util.CloudUploader
import com.example.perpustakaan2.util.PdfRendererHelper
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

// Form tambah dan edit data buku untuk admin, termasuk unggah sampul dan file PDF.
// Memakai layout activity_add_edit_book.xml dan terhubung ke BookRepository, CategoryRepository,
// CloudUploader, Firebase Storage/Firestore (koleksi bookMedia), serta EpustakaApi untuk terbit PDF privat.
// Dibuka dari AdminDashboardActivity (mode tambah baru atau edit lewat EXTRA_BOOK_ID).
class AddEditBookActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
    }

    private lateinit var binding: ActivityAddEditBookBinding

    private val bookRepository = BookRepository()
    private val categoryRepository = CategoryRepository()
    private lateinit var pdfHelper: PdfRendererHelper

    private var editingBookId: String? = null
    private var existingBook: Book? = null
    private var categoryList: List<Category> = emptyList()

    private var coverPathOrUrl: String = ""
    private var pdfPathOrUrl: String = ""
    private var pendingProtectedPdfFile: File? = null
    private var detectPagesJob: Job? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            handlePickedImage(it)
        }
    }

    private val pickPdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            handlePickedPdf(it)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddEditBookBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pdfHelper = PdfRendererHelper(this)
        editingBookId = intent.getStringExtra(EXTRA_BOOK_ID)

        setupToolbar()
        setupListeners()
        setUploadProgress(true, "Memuat data buku...")
        loadCategoriesAndBook()
    }

    // Atur judul toolbar dan label tombol sesuai mode tambah atau edit.
    private fun setupToolbar() {
        val isEdit = !editingBookId.isNullOrBlank()
        binding.toolbarAddEdit.title = if (isEdit) "Edit Buku" else "Tambah Buku"
        binding.btnSaveBook.text = if (isEdit) "💾 Simpan Perubahan" else "+ Tambah Buku"
        binding.btnCancelOrReset.text = if (isEdit) "❌ Batal" else "🔄 Reset"
        binding.toolbarAddEdit.setNavigationOnClickListener { finish() }
        binding.btnHeaderActionIcon.setOnClickListener { saveBook() }
    }

    // Pasang aksi pilih gambar/PDF, preview URL langsung, dan tombol simpan atau reset.
    private fun setupListeners() {
        binding.cardPickCover.setOnClickListener {
            pickImageLauncher.launch(arrayOf("image/*"))
        }

        binding.btnChangeCoverInEdit.setOnClickListener {
            pickImageLauncher.launch(arrayOf("image/*"))
        }

        binding.cardPickPdf.setOnClickListener { pickPdfLauncher.launch(arrayOf("application/pdf")) }
        binding.btnChoosePdf.setOnClickListener { pickPdfLauncher.launch(arrayOf("application/pdf")) }

        if (EpustakaApi.protectedBuild) {
            binding.tilPdfUrl.visibility = View.GONE
            binding.tvPdfStatus.text = "Belum ada file PDF dipilih"
            binding.tvPdfPageNotice.visibility = View.VISIBLE
            binding.tvPdfPageNotice.text = "Pilih PDF dari penyimpanan HP. Halaman buku akan diterbitkan otomatis ke server saat disimpan."
        } else {
            binding.tilPdfUrl.visibility = View.VISIBLE
        }

        binding.etCoverUrl.doAfterTextChanged { text ->
            val raw = text?.toString()?.trim() ?: ""
            val url = CloudUploader.convertToDirectDownloadUrl(raw)
            if (url.isNotBlank() && url != coverPathOrUrl) {
                coverPathOrUrl = url
                binding.ivCoverPreview.visibility = View.VISIBLE
                binding.layoutCoverPlaceholder.visibility = View.GONE
                binding.ivCoverPreview.load(url)
            }
        }

        binding.etPdfUrl.doAfterTextChanged { text ->
            val raw = text?.toString()?.trim() ?: ""
            val url = CloudUploader.convertToDirectDownloadUrl(raw)
            if (url.isNotBlank() && url != pdfPathOrUrl) {
                pdfPathOrUrl = url
                detectPdfPages(url)
            }
        }

        binding.btnSaveBook.setOnClickListener {
            saveBook()
        }

        binding.btnCancelOrReset.setOnClickListener {
            if (!editingBookId.isNullOrBlank()) {
                finish()
            } else {
                resetForm()
            }
        }
    }

    // Kosongkan semua field form dan bersihkan file PDF sementara di cache.
    private fun resetForm() {
        binding.etBookTitle.setText("")
        binding.etBookAuthor.setText("")
        binding.etBookSynopsis.setText("")
        val defaults = Book()
        binding.etBookInitialStock.setText(defaults.stokAwal.toString())
        binding.etBookMaxStock.setText(defaults.stokMaksimal.toString())
        binding.etBookKilatStock.setText(defaults.stokSesiKilat.toString())
        binding.etBookPages.setText("100")
        binding.spCategory.setSelection(0)
        binding.etBookTitle.clearFocus()
        binding.etCoverUrl.setText("")
        binding.etPdfUrl.setText("")
        coverPathOrUrl = ""
        pdfPathOrUrl = ""
        pendingProtectedPdfFile?.delete()
        pendingProtectedPdfFile = null
        binding.tvPdfStatus.text = "Belum ada file PDF dipilih"
        binding.btnChoosePdf.text = "Pilih File PDF"
        binding.ivCoverPreview.visibility = View.GONE
        binding.layoutCoverPlaceholder.visibility = View.VISIBLE
    }

    // Muat daftar kategori ke spinner, lalu isi field form kalau sedang mode edit.
    private fun loadCategoriesAndBook() {
        lifecycleScope.launch {
            val cats = try {
                categoryRepository.categoriesForEditor()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@AddEditBookActivity, "Kategori gagal dimuat. Periksa koneksi lalu coba lagi.", Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            categoryList = cats
            val names = cats.map { it.namaKategori }
            if (names.isEmpty()) {
                Toast.makeText(this@AddEditBookActivity, "Belum ada kategori. Buat kategori dahulu.", Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            val adapter = ArrayAdapter(this@AddEditBookActivity, R.layout.item_spinner_selected, names).apply {
                setDropDownViewResource(R.layout.item_spinner_dropdown)
            }
            binding.spCategory.adapter = adapter

            if (!editingBookId.isNullOrBlank()) {
                val bookRes = bookRepository.getBookForEditor(editingBookId!!)
                val book = bookRes.getOrNull()
                if (book == null) {
                    Toast.makeText(this@AddEditBookActivity, "Buku tidak bisa dimuat. Coba lagi.", Toast.LENGTH_SHORT).show()
                    finish()
                    return@launch
                }
                existingBook = book
                bindExistingBook(book)
            }
            setUploadProgress(false)
        }
    }

    // Tampilkan detail buku yang sudah ada ke form, termasuk status PDF privat di server.
    private fun bindExistingBook(book: Book) {
        binding.etBookTitle.setText(book.judul)
        binding.etBookAuthor.setText(book.penulis)
        binding.etBookSynopsis.setText(book.sinopsis)
        binding.etBookPages.setText(book.jumlahHalaman.toString())
        if (EpustakaApi.protectedBuild) {
            binding.tvStockExplanation.text = getString(R.string.book_stock_edit, book.totalStock)
        }
        binding.etBookInitialStock.setText(book.stokAwal.toString())
        binding.etBookMaxStock.setText(book.stokMaksimal.toString())
        binding.etBookKilatStock.setText(book.stokSesiKilat.toString())

        val catIndex = categoryList.indexOfFirst { it.id == book.kategoriId }.takeIf { it >= 0 }
            ?: categoryList.indexOfFirst { it.namaKategori == book.namaKategori }
        if (catIndex >= 0) binding.spCategory.setSelection(catIndex)

        binding.btnChangeCoverInEdit.visibility = View.VISIBLE
        if (book.urlSampul.isNotBlank()) {
            coverPathOrUrl = book.urlSampul
            binding.etCoverUrl.setText(book.urlSampul)
            binding.ivCoverPreview.visibility = View.VISIBLE
            binding.layoutCoverPlaceholder.visibility = View.GONE
            binding.ivCoverPreview.load(book.urlSampul)
        }

        if (EpustakaApi.protectedBuild) {
            binding.tvPdfStatus.text = if (book.draft) "Draf. Pilih PDF untuk menerbitkan buku."
                else "PDF privat. Pilih file baru untuk mengganti isi buku."
            binding.btnChoosePdf.text = if (book.draft) "Pilih File PDF" else "Ganti File PDF"
        } else if (book.urlPdf.isNotBlank()) {
            pdfPathOrUrl = book.urlPdf
            binding.etPdfUrl.setText(book.urlPdf)
            binding.tvPdfStatus.text = "Dokumen PDF terpasang"
            binding.btnChoosePdf.text = "Ganti File PDF"
        }
    }

    // Kunci tombol interaksi selama proses kompresi atau unggah sedang berjalan.
    private fun setUploadProgress(isLoading: Boolean, message: String = "") {
        binding.layoutUploadProgress.visibility = if (isLoading) View.VISIBLE else View.GONE
        binding.tvUploadProgress.text = message
        binding.btnSaveBook.isEnabled = !isLoading
        binding.btnHeaderActionIcon.isEnabled = !isLoading
        binding.btnChangeCoverInEdit.isEnabled = !isLoading
        binding.btnCancelOrReset.isEnabled = !isLoading
        binding.cardPickCover.isEnabled = !isLoading
        binding.btnChoosePdf.isEnabled = !isLoading
        binding.cardPickPdf.isEnabled = !isLoading
    }

    // Kompres foto sampul pilihan admin lalu unggah ke CloudUploader (fallback ke Firebase Storage).
    private fun handlePickedImage(uri: Uri) {
        setUploadProgress(true, "Mengompresi dan mengunggah sampul...")
        lifecycleScope.launch {
            val localFile = File(cacheDir, "cover_${System.currentTimeMillis()}.jpg")
            try {
                withContext(Dispatchers.IO) {
                    compressCoverImage(uri, localFile)
                }

                // Tampilkan preview lokal sementara proses unggah berlangsung
                binding.ivCoverPreview.visibility = View.VISIBLE
                binding.layoutCoverPlaceholder.visibility = View.GONE
                binding.ivCoverPreview.load(localFile)

                val uploadRes = CloudUploader.uploadFile(localFile, "image/jpeg")
                val finalUrl = uploadRes.getOrElse {
                    try {
                        val fileName = "cover_${UUID.randomUUID()}.jpg"
                        val storageRef = FirebaseStorage.getInstance().reference.child("covers/$fileName")
                        storageRef.putFile(Uri.fromFile(localFile)).await()
                        storageRef.downloadUrl.await().toString()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("AddEditBookActivity", "Cadangan unggahan gagal: ${error.javaClass.simpleName}")
                        null
                    }
                }

                if (finalUrl != null && (finalUrl.startsWith("http://") || finalUrl.startsWith("https://"))) {
                    coverPathOrUrl = finalUrl
                    binding.etCoverUrl.setText(finalUrl)
                    imageLoader.enqueue(
                        ImageRequest.Builder(this@AddEditBookActivity)
                            .data(finalUrl)
                            .build()
                    )
                    Toast.makeText(this@AddEditBookActivity, "Foto sampul berhasil diunggah!", Toast.LENGTH_SHORT).show()
                } else {
                    restoreCoverPreview()
                    AlertDialog.Builder(this@AddEditBookActivity)
                        .setTitle("Gagal Mengunggah Sampul")
                        .setMessage("Coba lagi nanti.")
                        .setPositiveButton("Mengerti", null)
                        .show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                restoreCoverPreview()
                Toast.makeText(this@AddEditBookActivity, Constants.translateError(e, "Sampul gagal disiapkan. Pilih gambar lain."), Toast.LENGTH_LONG).show()
            } finally {
                localFile.delete()
                setUploadProgress(false)
            }
        }
    }

    private fun restoreCoverPreview() {
        if (coverPathOrUrl.isNotBlank()) {
            binding.ivCoverPreview.visibility = View.VISIBLE
            binding.layoutCoverPlaceholder.visibility = View.GONE
            binding.ivCoverPreview.load(coverPathOrUrl)
        } else {
            binding.ivCoverPreview.visibility = View.GONE
            binding.layoutCoverPlaceholder.visibility = View.VISIBLE
        }
    }

    private fun copyUriToFile(uri: Uri, targetFile: File) {
        val inputStream = contentResolver.openInputStream(uri)
            ?: throw UserMessage("Berkas tidak bisa dibuka. Pilih berkas lain.")
        var totalBytes = 0L
        inputStream.use { input ->
            FileOutputStream(targetFile).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    totalBytes += read
                }
                output.flush()
            }
        }
        if (totalBytes <= 0L || !targetFile.exists() || targetFile.length() <= 0L) {
            targetFile.delete()
            throw UserMessage("Berkas kosong. Pilih berkas lain.")
        }
    }

    private fun decodeSampledBitmap(file: File, maxDim: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxDim * 2 || boundsOpts.outHeight / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }
        return try {
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    // Baca gambar dari Uri, perbaiki rotasi EXIF, kecilkan maksimal 600px, lalu simpan jadi JPEG.
    private fun compressCoverImage(uri: Uri, targetFile: File) {
        val rawTemp = File(cacheDir, "raw_cover_${System.currentTimeMillis()}.tmp")
        try {
            copyUriToFile(uri, rawTemp)

            val orientation = try {
                ExifInterface(rawTemp.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val maxDim = 600
            var bitmap = decodeSampledBitmap(rawTemp, maxDim)
            if (bitmap != null) {
                bitmap = applyExifOrientation(bitmap, orientation)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(rawTemp)
                bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    if (w > maxDim || h > maxDim) {
                        val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
                        decoder.setTargetSize(
                            (w * ratio).toInt().coerceAtLeast(1),
                            (h * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }

            val decoded = bitmap
                ?: throw UserMessage("Gambar tidak bisa dibuka. Pilih gambar JPG, PNG, atau WebP lain.")

            val ratio = minOf(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height, 1f)
            val scaled = if (ratio < 1f) {
                val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            try {
                FileOutputStream(targetFile).use { out ->
                    if (!scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)) {
                        throw IOException("Gagal mengompresi gambar ke JPEG.")
                    }
                }
            } finally {
                scaled.recycle()
            }

            if (!targetFile.exists() || targetFile.length() <= 0L) {
                throw IOException("Hasil kompresi gambar kosong.")
            }
        } finally {
            rawTemp.delete()
        }
    }

    private fun isValidPdfHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 5) return false
        return try {
            val buf = ByteArray(1024)
            val read = FileInputStream(file).use { it.read(buf) }
            if (read <= 0) false else String(buf, 0, read, Charsets.ISO_8859_1).contains("%PDF-")
        } catch (_: Exception) {
            false
        }
    }

    // Cek header dan ukuran PDF, hitung halaman, lalu simpan lokal (protected) atau unggah ke cloud.
    private fun handlePickedPdf(uri: Uri) {
        if (EpustakaApi.protectedBuild) {
            setUploadProgress(true, "Memeriksa berkas PDF...")
            lifecycleScope.launch {
                val localFile = File(cacheDir, "pending_pdf_${System.currentTimeMillis()}.pdf")
                try {
                    val detectedPages = withContext(Dispatchers.IO) {
                        copyUriToFile(uri, localFile)
                        if (!isValidPdfHeader(localFile)) {
                            throw UserMessage("PDF tidak bisa dibuka. Pilih berkas lain.")
                        }
                        if (localFile.length() > 30L * 1024L * 1024L) {
                            throw UserMessage("Ukuran PDF maksimal 30 MB.")
                        }
                        PdfRendererHelper.countPagesInLocalFile(localFile)
                    }

                    pendingProtectedPdfFile?.delete()
                    pendingProtectedPdfFile = localFile

                    val sizeKb = (localFile.length() / 1024L).coerceAtLeast(1L)
                    val sizeLabel = if (sizeKb >= 1024L) {
                        String.format(java.util.Locale.US, "%.1f MB", sizeKb / 1024.0)
                    } else {
                        "$sizeKb KB"
                    }
                    binding.tvPdfStatus.text = "PDF siap diterbitkan ($sizeLabel)"
                    binding.btnChoosePdf.text = "Ganti File PDF"
                    binding.tvPdfPageNotice.visibility = View.VISIBLE
                    if (detectedPages > 0) {
                        binding.etBookPages.setText(detectedPages.toString())
                        binding.tvPdfPageNotice.text = "Terdeteksi $detectedPages halaman. Klik Simpan untuk mengunggah dan menerbitkan ke server."
                    } else {
                        binding.tvPdfPageNotice.text = "File PDF siap. Klik Simpan untuk mengunggah dan menerbitkan ke server."
                    }
                    Toast.makeText(this@AddEditBookActivity, "File PDF siap diterbitkan saat buku disimpan.", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    localFile.delete()
                    Toast.makeText(this@AddEditBookActivity, Constants.translateError(e, "PDF gagal disiapkan. Pilih berkas lain."), Toast.LENGTH_LONG).show()
                } finally {
                    setUploadProgress(false)
                }
            }
            return
        }

        setUploadProgress(true, "Menyiapkan dan mengunggah berkas PDF ke Cloud...")
        lifecycleScope.launch {
            val localFile = File(cacheDir, "doc_${System.currentTimeMillis()}.pdf")
            try {
                val detectedPages = withContext(Dispatchers.IO) {
                    copyUriToFile(uri, localFile)
                    if (!isValidPdfHeader(localFile)) {
                        throw UserMessage("PDF tidak bisa dibuka. Pilih berkas lain.")
                    }
                    PdfRendererHelper.countPagesInLocalFile(localFile)
                }

                if (detectedPages > 0) {
                    binding.etBookPages.setText(detectedPages.toString())
                    binding.tvPdfPageNotice.visibility = View.VISIBLE
                    binding.tvPdfPageNotice.text = "Otomatis terdeteksi: $detectedPages halaman"
                }

                val uploadRes = CloudUploader.uploadFile(localFile, "application/pdf")
                val finalUrl = uploadRes.getOrElse {
                    try {
                        val fileName = "doc_${UUID.randomUUID()}.pdf"
                        val storageRef = FirebaseStorage.getInstance().reference.child("books/$fileName")
                        storageRef.putFile(Uri.fromFile(localFile)).await()
                        storageRef.downloadUrl.await().toString()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("AddEditBookActivity", "Cadangan unggahan gagal: ${error.javaClass.simpleName}")
                        null
                    }
                }

                if (finalUrl != null && (finalUrl.startsWith("http://") || finalUrl.startsWith("https://"))) {
                    withContext(Dispatchers.IO) {
                        PdfRendererHelper.saveToCache(this@AddEditBookActivity, finalUrl, localFile)
                    }
                    pdfPathOrUrl = finalUrl
                    binding.etPdfUrl.setText(finalUrl)
                    binding.tvPdfStatus.text = "Dokumen Cloud: Berhasil terpasang"
                    Toast.makeText(this@AddEditBookActivity, "File PDF berhasil diunggah ke Cloud!", Toast.LENGTH_SHORT).show()
                } else {
                    AlertDialog.Builder(this@AddEditBookActivity)
                        .setTitle("Gagal Mengunggah PDF")
                        .setMessage("Coba lagi nanti.")
                        .setPositiveButton("Mengerti", null)
                        .show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(this@AddEditBookActivity, Constants.translateError(e, "PDF gagal disiapkan. Pilih berkas lain."), Toast.LENGTH_LONG).show()
            } finally {
                localFile.delete()
                setUploadProgress(false)
            }
        }
    }

    // Deteksi jumlah halaman PDF otomatis dari URL input dengan jeda 400ms.
    private fun detectPdfPages(source: String) {
        if (source.isBlank()) return
        detectPagesJob?.cancel()
        binding.tvPdfPageNotice.visibility = View.VISIBLE
        binding.tvPdfPageNotice.text = "Memeriksa jumlah halaman PDF..."
        detectPagesJob = lifecycleScope.launch {
            delay(400)
            val res = pdfHelper.openPdfFromUrl(source)
            res.fold(
                onSuccess = { count ->
                    binding.etBookPages.setText(count.toString())
                    binding.tvPdfPageNotice.text = "Otomatis terdeteksi: $count halaman"
                },
                onFailure = {
                    binding.tvPdfPageNotice.text = "Gagal mendeteksi halaman otomatis. Masukkan manual."
                }
            )
        }
    }

    // Validasi input, simpan metadata buku ke Firestore, lalu terbitkan PDF privat ke EpustakaApi jika ada.
    private fun saveBook() {
        if (!binding.btnSaveBook.isEnabled) return
        if (EpustakaApi.protectedBuild && (existingBook == null || existingBook?.draft == true) &&
            pendingProtectedPdfFile?.isFile != true) {
            Toast.makeText(this, "Pilih file PDF sebelum menerbitkan buku.", Toast.LENGTH_SHORT).show()
            return
        }
        val title = binding.etBookTitle.text.toString().trim()
        val author = binding.etBookAuthor.text.toString().trim()
        val synopsis = binding.etBookSynopsis.text.toString().trim()
        val pagesStr = binding.etBookPages.text.toString().trim()
        val stockStr = binding.etBookInitialStock.text.toString().trim()
        val maxStockStr = binding.etBookMaxStock.text.toString().trim()
        val kilatStr = binding.etBookKilatStock.text.toString().trim()

        if (title.isEmpty() || author.isEmpty()) {
            Toast.makeText(this, "Judul dan Penulis wajib diisi", Toast.LENGTH_SHORT).show()
            return
        }

        val pages = pagesStr.toIntOrNull() ?: 100
        val stock = stockStr.ifBlank { "5" }.toIntOrNull() ?: -1
        val maxStock = maxStockStr.ifBlank { stock.toString() }.toIntOrNull() ?: -1
        val kilat = kilatStr.ifBlank { "3" }.toIntOrNull() ?: -1
        if (stock < 0 || maxStock < stock || kilat < 0) {
            Toast.makeText(this, "Periksa stok awal, maksimum, dan sesi kilat.", Toast.LENGTH_SHORT).show()
            return
        }

        val selectedCat = categoryList.getOrNull(binding.spCategory.selectedItemPosition)
        if (selectedCat == null) {
            Toast.makeText(this, "Pilih kategori.", Toast.LENGTH_SHORT).show()
            return
        }
        val selectedCatName = selectedCat.namaKategori
        val categoryId = selectedCat.id

        val inputPdf = binding.etPdfUrl.text.toString().trim()
        val finalPdfUrl = when {
            com.example.perpustakaan2.data.repository.EpustakaApi.protectedBuild -> ""
            inputPdf.isNotEmpty() -> inputPdf
            else -> pdfPathOrUrl
        }

        val inputCover = binding.etCoverUrl.text.toString().trim()
        val finalCoverUrl = if (inputCover.isNotEmpty()) inputCover else coverPathOrUrl

        val bookToSave = (existingBook ?: Book()).copy(
            id = editingBookId ?: existingBook?.id ?: "",
            judul = title,
            penulis = author,
            sinopsis = synopsis,
            kategoriId = categoryId,
            namaKategori = selectedCatName,
            urlSampul = finalCoverUrl,
            urlPdf = finalPdfUrl,
            jumlahHalaman = pages,
            stokAwal = stock,
            stokTersedia = stock,
            stokMaksimal = maxStock,
            stokSesiKilat = kilat
        )

        setUploadProgress(true, "Menyimpan buku...")
        lifecycleScope.launch {
            bookRepository.saveBook(bookToSave, existingBook).fold(
                onSuccess = { saved ->
                    val savedBookId = saved.id
                    editingBookId = savedBookId
                    existingBook = saved

                    val pendingPdf = pendingProtectedPdfFile
                    if (EpustakaApi.protectedBuild && pendingPdf != null && pendingPdf.exists()) {
                        setUploadProgress(true, "Mengunggah & merender halaman PDF ke server...")
                        try {
                            val published = EpustakaApi().uploadPdf(savedBookId, pendingPdf)
                            val totalPages = published.optInt("totalPages", pages)
                            pendingPdf.delete()
                            pendingProtectedPdfFile = null
                            Toast.makeText(
                                this@AddEditBookActivity,
                                "Buku & $totalPages halaman PDF berhasil diterbitkan!",
                                Toast.LENGTH_LONG
                            ).show()
                            finish()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AlertDialog.Builder(this@AddEditBookActivity)
                                .setTitle("PDF belum diterbitkan")
                                .setMessage(
                                    "Buku tersimpan. ${Constants.translateError(e, "PDF belum bisa diterbitkan. Tekan Simpan untuk mencoba lagi.")}"
                                )
                                .setPositiveButton("Mengerti", null)
                                .show()
                        } finally {
                            setUploadProgress(false)
                        }
                    } else {
                        setUploadProgress(false)
                        Toast.makeText(this@AddEditBookActivity, "Buku berhasil disimpan!", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                },
                onFailure = { e ->
                    setUploadProgress(false)
                    Toast.makeText(this@AddEditBookActivity, Constants.translateError(e, "Buku gagal disimpan. Coba lagi."), Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        pendingProtectedPdfFile?.delete()
        pendingProtectedPdfFile = null
        pdfHelper.close()
    }
}
