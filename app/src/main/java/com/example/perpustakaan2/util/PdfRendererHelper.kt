package com.example.perpustakaan2.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Buka, cache, hitung halaman, dan render halaman berkas PDF menjadi Bitmap memakai Android PdfRenderer.
 * Terhubung ke `CloudUploader` (konversi link unduh & OkHttpClient) dan cache lokal `pdf_cache`.
 * Dipakai oleh PdfReaderActivity untuk membaca buku dan AddEditBookActivity untuk menghitung jumlah halaman PDF.
 */
class PdfRendererHelper(private val context: Context) {

    companion object {
        // Buat path file cache PDF unik berdasarkan hash MD5 dari URL sumber.
        fun getCacheFileForUrl(context: Context, url: String): File {
            val cacheFolder = File(context.cacheDir, "pdf_cache").apply { mkdirs() }
            val md5 = try {
                val digest = MessageDigest.getInstance("MD5")
                val hashBytes = digest.digest(url.trim().toByteArray())
                hashBytes.joinToString("") { "%02x".format(it) }
            } catch (_: Exception) {
                url.hashCode().toString()
            }
            return File(cacheFolder, "$md5.pdf")
        }

        // Salin file PDF lokal ke folder cache supaya tidak perlu diunduh ulang saat dibuka kembali.
        fun saveToCache(context: Context, url: String, sourceFile: File) {
            try {
                if (sourceFile.exists() && sourceFile.length() > 0) {
                    val target = getCacheFileForUrl(context, url)
                    sourceFile.copyTo(target, overwrite = true)
                }
            } catch (_: Exception) {}
        }

        // Hitung total halaman berkas PDF lokal secara cepat lalu langsung tutup resource-nya.
        fun countPagesInLocalFile(file: File): Int {
            if (!file.exists() || file.length() == 0L) return 0
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            return try {
                pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd)
                renderer.pageCount
            } catch (_: Exception) {
                0
            } finally {
                try { renderer?.close() } catch (_: Exception) {}
                try { pfd?.close() } catch (_: Exception) {}
            }
        }
    }

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var activePdfFile: File? = null

    var pageCount: Int = 0
        private set

    // Buka PDF dari file lokal, content URI, cache, atau unduh dari URL lalu validasi header %PDF.
    suspend fun openPdfFromUrl(urlStr: String): Result<Int> = withContext(Dispatchers.IO) {
        try {
            close()

            val cleanUrl = urlStr.trim()
            if (cleanUrl.isBlank()) {
                throw UserMessage("Buku ini belum memiliki berkas yang bisa dibaca.")
            }

            // 1. Jika sumber berkas adalah URI lokal perangkat (file://)
            if (cleanUrl.startsWith("file://")) {
                val cleanPath = cleanUrl.removePrefix("file://")
                val localFile = File(cleanPath)
                if (localFile.exists() && localFile.length() > 0) {
                    fileDescriptor = ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    pdfRenderer = PdfRenderer(fileDescriptor!!)
                    pageCount = pdfRenderer?.pageCount ?: 0
                    return@withContext Result.success(pageCount)
                } else {
                    throw UserMessage("Berkas buku belum tersedia di perangkat ini.")
                }
            }

            // 2. Jika sumber berkas adalah URI content provider Android (content://)
            if (cleanUrl.startsWith("content://")) {
                val uri = Uri.parse(cleanUrl)
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    fileDescriptor = pfd
                    pdfRenderer = PdfRenderer(fileDescriptor!!)
                    pageCount = pdfRenderer?.pageCount ?: 0
                    return@withContext Result.success(pageCount)
                } else {
                    throw UserMessage("Berkas buku tidak bisa dibuka.")
                }
            }

            // 3. Jika sumber adalah URL web (http:// atau https://)
            val directUrl = CloudUploader.convertToDirectDownloadUrl(cleanUrl)
            val cachedFile = getCacheFileForUrl(context, directUrl)

            // Cek apakah berkas sudah ada di cache lokal dan merupakan PDF valid
            if (cachedFile.exists() && cachedFile.length() > 0 && validatePdfHeader(cachedFile)) {
                activePdfFile = cachedFile
                fileDescriptor = ParcelFileDescriptor.open(cachedFile, ParcelFileDescriptor.MODE_READ_ONLY)
                pdfRenderer = PdfRenderer(fileDescriptor!!)
                pageCount = pdfRenderer?.pageCount ?: 0
                return@withContext Result.success(pageCount)
            }

            // Jika belum ada di cache, unduh menggunakan OkHttpClient
            val request = Request.Builder()
                .url(directUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/119.0.0.0 Mobile Safari/537.36")
                .header("Accept", "*/*")
                .build()

            val response = CloudUploader.client.newCall(request).execute()
            if (!response.isSuccessful) {
                throw IOException("Server mengembalikan kode HTTP ${response.code}: ${response.message}")
            }

            val body = response.body ?: throw IOException("Konten unduhan kosong")
            val tempDownload = File.createTempFile("epustaka_dl_", ".tmp", context.cacheDir)

            tempDownload.outputStream().use { output ->
                body.byteStream().copyTo(output)
            }

            // Validasi format file PDF
            if (!validatePdfHeader(tempDownload)) {
                tempDownload.delete()
                throw UserMessage("Berkas buku tidak bisa dibaca.")
            }

            // Simpan ke cache permanen
            tempDownload.copyTo(cachedFile, overwrite = true)
            tempDownload.delete()

            activePdfFile = cachedFile
            fileDescriptor = ParcelFileDescriptor.open(cachedFile, ParcelFileDescriptor.MODE_READ_ONLY)
            pdfRenderer = PdfRenderer(fileDescriptor!!)
            pageCount = pdfRenderer?.pageCount ?: 0

            Result.success(pageCount)
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        } catch (e: Exception) {
            close()
            Result.failure(e)
        }
    }

    // Periksa 4 byte pertama berkas untuk memastikan isinya benar dokumen PDF (%PDF), bukan halaman error.
    private fun validatePdfHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            file.inputStream().use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 &&
                        header[0] == '%'.code.toByte() &&
                        header[1] == 'P'.code.toByte() &&
                        header[2] == 'D'.code.toByte() &&
                        header[3] == 'F'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    // Render satu halaman PDF sesuai lebar target dengan mempertahankan rasio aspek aslinya.
    suspend fun renderPage(pageIndex: Int, targetWidth: Int = 1080): Bitmap? = withContext(Dispatchers.Default) {
        val renderer = pdfRenderer ?: return@withContext null
        if (pageIndex < 0 || pageIndex >= renderer.pageCount) return@withContext null

        var page: PdfRenderer.Page? = null
        try {
            page = renderer.openPage(pageIndex)
            val aspectRatio = page.height.toFloat() / page.width.toFloat()
            val targetHeight = (targetWidth * aspectRatio).toInt().coerceAtLeast(100)

            val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
        } catch (_: Exception) {
            null
        } finally {
            page?.close()
        }
    }

    // Tutup PdfRenderer dan ParcelFileDescriptor serta bersihkan berkas sementara bila ada.
    fun close() {
        try {
            pdfRenderer?.close()
        } catch (_: Exception) {}
        try {
            fileDescriptor?.close()
        } catch (_: Exception) {}
        try {
            // Hapus file sementara jika bukan berkas cache permanen
            if (activePdfFile != null && activePdfFile!!.name.startsWith("epustaka_")) {
                activePdfFile?.delete()
            }
        } catch (_: Exception) {}

        pdfRenderer = null
        fileDescriptor = null
        activePdfFile = null
        pageCount = 0
    }
}
