package com.example.perpustakaan2.data.repository

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.perpustakaan2.BuildConfig
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal class EpustakaApi {
    companion object {
        private val endpoint = BuildConfig.EPUSTAKA_API_URL.trimEnd('/')
        val configured: Boolean get() = endpoint.startsWith("https://")
        val protectedBuild: Boolean get() = configured || !BuildConfig.DEBUG
    }

    suspend fun get(path: String): JSONObject = JSONObject(
        request(path, null) { it.readBytes().decodeToString() }
    )

    suspend fun post(path: String, body: JSONObject = JSONObject()): JSONObject = JSONObject(
        request(path, body) { it.readBytes().decodeToString() }
    )

    suspend fun page(bookId: String, number: Int, access: String): Bitmap =
        request("/reader/$bookId/page/$number?access=$access", null) { input ->
            BitmapFactory.decodeStream(input) ?: error("Halaman gagal ditampilkan.")
        }

    suspend fun uploadPdf(bookId: String, file: File): JSONObject {
        check(configured) { "Layanan server E-Pustaka belum terhubung." }
        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
        return withContext(Dispatchers.IO) {
            val connection = URL("$endpoint/admin/books/$bookId/pdf").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 120_000
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.doOutput = true
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                connection.setRequestProperty("Content-Type", "application/pdf")
                connection.setFixedLengthStreamingMode(file.length())
                file.inputStream().use { input ->
                    connection.outputStream.use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val message = connection.errorStream?.bufferedReader()?.use { reader ->
                        runCatching { JSONObject(reader.readText()).optString("message") }.getOrNull()
                    }
                    throw ApiError(code, message?.takeIf(String::isNotBlank) ?: when (code) {
                        401 -> "Silakan masuk kembali."
                        403 -> "Upload PDF hanya tersedia untuk admin."
                        404 -> "Data buku tidak ditemukan di server."
                        413 -> "Ukuran file PDF melebihi batas maksimal 30 MB."
                        else -> "Gagal menerbitkan PDF ke server. Coba lagi."
                    })
                }
                JSONObject(connection.inputStream.use { it.readBytes().decodeToString() })
            } finally {
                connection.disconnect()
            }
        }
    }

    private suspend fun <T> request(path: String, body: JSONObject?, decode: (java.io.InputStream) -> T): T {
        check(configured) { "Layanan E-Pustaka Plus dan laporan belum terhubung." }
        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
        return withContext(Dispatchers.IO) {
            val connection = URL(endpoint + path).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 20_000
                connection.instanceFollowRedirects = false
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
                }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val message = connection.errorStream?.bufferedReader()?.use { reader ->
                        runCatching { JSONObject(reader.readText()).optString("message") }.getOrNull()
                    }
                    throw ApiError(code, message?.takeIf(String::isNotBlank) ?: when (code) {
                        401 -> "Silakan masuk kembali."
                        403 -> "Anda tidak memiliki akses."
                        404 -> "Data tidak tersedia."
                        else -> "Layanan sementara tidak tersedia. Coba lagi."
                    })
                }
                connection.inputStream.use(decode)
            } finally {
                connection.disconnect()
            }
        }
    }
}

internal class ApiError(val status: Int, message: String) : Exception(message)

internal suspend fun libraryAction(action: String, field: String, id: String, type: String = "pinjam"): Result<JSONObject> =
    try {
        Result.success(EpustakaApi().post("/library/action", JSONObject().apply {
            put("action", action)
            put(field, id)
            put("tipe", type)
        }))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }
