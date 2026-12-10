package com.example.perpustakaan2

import com.example.perpustakaan2.data.repository.ApiError
import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.UnknownHostException

class ErrorMessagesTest {
    @Test
    fun unknownErrorsUseTheMessageForTheAction() {
        val fallback = "Foto profil gagal disimpan. Coba lagi."
        val error = IllegalStateException("Gagal karena StorageException: HTTP 403, /private/avatars")
        assertEquals(fallback, Constants.translateError(error, fallback))
    }

    @Test
    fun knownNetworkAndValidationProblemsKeepHelpfulMessages() {
        assertEquals(
            "Periksa koneksi internet, lalu coba lagi.",
            Constants.translateError(UnknownHostException("https://example.com/private/path"))
        )
        val warning = "Foto kosong. Pilih foto lain."
        assertEquals(warning, Constants.translateError(UserMessage(warning)))
        assertEquals(warning, Constants.translateError(IllegalStateException("Operasi gagal", UserMessage(warning))))
    }

    @Test
    fun onlyKnownServerResponsesCanSupplyASpecificMessage() {
        assertEquals(
            "Buku sedang dipinjam. Silakan masuk antrean.",
            Constants.translateError(ApiError(409, "Stok habis. Silakan masuk antrean."))
        )
        assertEquals("Silakan masuk kembali.", Constants.translateError(ApiError(401, "Expired token xyz")))
        assertEquals(
            "PDF belum bisa diterbitkan. Coba lagi.",
            Constants.translateError(ApiError(503, "Upload failed (Python stack trace)", "PDF belum bisa diterbitkan. Coba lagi."))
        )
    }
}
